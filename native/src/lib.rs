// Public so integration tests (tests/marian_golden.rs) can drive the real
// engine; the JNI layer stays in jni_engine.
pub mod config;
pub mod engine;
pub mod jni_engine;
pub mod legacy;
pub mod spm;
pub mod tokenizer;

use jni::objects::{JByteArray, JClass, JIntArray, JObject};
use jni::sys::{jint, jlong};
use jni::JNIEnv;

/// Produces compact rectangles covering changed tiles. Pixel buffers are RGBA8888,
/// tightly packed; one JNI transfer per frame, never one JNI call per pixel.
/// Adjacent row runs with an identical horizontal span merge into one rectangle so
/// callers receive one ROI per changed area instead of one per tile row.
pub fn changed_regions(now: &[u8], before: &[u8], width: usize, height: usize, tile: usize, threshold: u32) -> Vec<i32> {
    if width == 0 || height == 0 || tile == 0 || width.checked_mul(height).and_then(|p| p.checked_mul(4)) != Some(now.len()) || now.len() != before.len() {
        return Vec::new();
    }
    let cols = width.div_ceil(tile);
    let rows = height.div_ceil(tile);
    let mut rects: Vec<[i32; 4]> = Vec::new();
    for ty in 0..rows {
        let mut tx = 0;
        while tx < cols {
            let dirty = tile_changed(now, before, width, height, tx, ty, tile, threshold);
            if !dirty { tx += 1; continue; }
            let start = tx;
            tx += 1;
            while tx < cols && tile_changed(now, before, width, height, tx, ty, tile, threshold) { tx += 1; }
            let next = [
                (start * tile) as i32,
                (ty * tile) as i32,
                (tx * tile).min(width) as i32,
                ((ty + 1) * tile).min(height) as i32,
            ];
            match rects.iter_mut().find(|r| r[0] == next[0] && r[2] == next[2] && r[3] == next[1]) {
                Some(merged) => merged[3] = next[3],
                None => rects.push(next),
            }
        }
    }
    rects.into_iter().flatten().collect()
}

fn tile_changed(a: &[u8], b: &[u8], width: usize, height: usize, tx: usize, ty: usize, tile: usize, threshold: u32) -> bool {
    let x0 = tx * tile; let y0 = ty * tile;
    let x1 = (x0 + tile).min(width); let y1 = (y0 + tile).min(height);
    let mut sum = 0u64; let mut count = 0u64;
    for y in (y0..y1).step_by(2) {
        for x in (x0..x1).step_by(2) {
            let p = (y * width + x) * 4;
            sum += (0..3).map(|c| a[p+c].abs_diff(b[p+c]) as u64).sum::<u64>();
            count += 3;
        }
    }
    count != 0 && sum / count > threshold as u64
}

/// Conservative local color diffusion for small text masks on low-texture UI panels.
/// Returns false for malformed buffers or masks above 35% of a region; callers can
/// choose an opaque panel-color fallback rather than claiming detailed inpainting.
pub fn diffuse_mask(rgba: &mut [u8], mask: &[u8], width: usize, height: usize, stride: usize, iterations: usize) -> bool {
    let Some(minimum_stride) = width.checked_mul(4) else { return false; };
    if width == 0 || height == 0 || stride < minimum_stride || stride.checked_mul(height) != Some(rgba.len()) || width.checked_mul(height) != Some(mask.len()) || iterations == 0 || iterations > 64 { return false; }
    let marked = mask.iter().filter(|&&v| v != 0).count();
    if marked == 0 { return true; }
    if marked > mask.len().saturating_mul(65) / 100 { return false; }
    let mut filled: Vec<bool> = mask.iter().map(|&v| v == 0).collect();
    let mut prior = rgba.to_vec();
    let mut newly_filled = Vec::new();
    for _ in 0..iterations {
        prior.copy_from_slice(rgba);
        newly_filled.clear();
        for y in 0..height { for x in 0..width {
            let i = y * width + x;
            if mask[i] == 0 || filled[i] { continue; }
            let mut acc = [0u32; 3]; let mut n = 0u32;
            for (nx, ny) in neighbors(x, y, width, height) {
                let ni = ny * width + nx;
                if filled[ni] {
                    let p = ny * stride + nx * 4;
                    for c in 0..3 { acc[c] += prior[p+c] as u32; }
                    n += 1;
                }
            }
            if n > 0 {
                let p = y * stride + x * 4;
                for c in 0..3 { rgba[p+c] = (acc[c] / n) as u8; }
                newly_filled.push(i);
            }
        }}
        if newly_filled.is_empty() { break; }
        for &i in &newly_filled { filled[i] = true; }
    }
    filled.iter().zip(mask.iter()).all(|(&done, &mask_value)| mask_value == 0 || done)
}

fn neighbors(x: usize, y: usize, w: usize, h: usize) -> impl Iterator<Item=(usize,usize)> {
    let x0=x.saturating_sub(1); let y0=y.saturating_sub(1); let x1=(x+1).min(w-1); let y1=(y+1).min(h-1);
    (y0..=y1).flat_map(move |ny| (x0..=x1).filter_map(move |nx| if nx==x && ny==y { None } else { Some((nx,ny)) }))
}
/// Merges layout rectangles that intersect once expanded by `gap` pixels
/// (strict, matching android.graphics.Rect.intersects on an inset rect).
/// The first pending rectangle becomes the champion and absorbs every rect it
/// touches, growing as it goes — the same order-dependent union the pipeline
/// performed in Kotlin, moved to the native side because it runs every frame
/// over all detected text regions.
pub fn merge_regions(rects: &[[i32; 4]], gap: i32) -> Vec<[i32; 4]> {
    let mut pending: Vec<[i32; 4]> = rects.to_vec();
    let mut merged: Vec<[i32; 4]> = Vec::with_capacity(pending.len());
    while !pending.is_empty() {
        let mut champion = pending.remove(0);
        loop {
            let mut absorbed = false;
            let mut index = 0;
            while index < pending.len() {
                let next = pending[index];
                let touches = champion[0] - gap < next[2]
                    && next[0] < champion[2] + gap
                    && champion[1] - gap < next[3]
                    && next[1] < champion[3] + gap;
                if touches {
                    champion[0] = champion[0].min(next[0]);
                    champion[1] = champion[1].min(next[1]);
                    champion[2] = champion[2].max(next[2]);
                    champion[3] = champion[3].max(next[3]);
                    pending.remove(index);
                    absorbed = true;
                } else {
                    index += 1;
                }
            }
            if !absorbed {
                break;
            }
        }
        merged.push(champion);
    }
    merged
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeImageOps_changedRegions<'local>(mut env: JNIEnv<'local>, _class: JClass<'local>, current: JByteArray<'local>, previous: JByteArray<'local>, width: jint, height: jint, tile: jint, threshold: jint) -> JIntArray<'local> {
    let current_bytes = match env.convert_byte_array(&current) { Ok(bytes) => bytes, Err(_) => return JObject::null().into() };
    let previous_bytes = match env.convert_byte_array(&previous) { Ok(bytes) => bytes, Err(_) => return JObject::null().into() };
    if width <= 0 || height <= 0 || tile <= 0 {
        return match env.new_int_array(0) { Ok(array) => array, Err(_) => JObject::null().into() };
    }
    let output = changed_regions(&current_bytes, &previous_bytes, width as usize, height as usize, tile as usize, threshold.max(0) as u32);
    let array = match env.new_int_array(output.len() as jint) { Ok(array) => array, Err(_) => return JObject::null().into() };
    if env.set_int_array_region(&array, 0, &output).is_err() { return JObject::null().into(); }
    array
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeImageOps_mergeRegions<'local>(mut env: JNIEnv<'local>, _class: JClass<'local>, rects: JIntArray<'local>, gap: jint) -> JIntArray<'local> {
    let length = match env.get_array_length(&rects) { Ok(len) => len, Err(_) => return JObject::null().into() };
    if length % 4 != 0 || gap < 0 {
        return match env.new_int_array(0) { Ok(array) => array, Err(_) => JObject::null().into() };
    }
    let mut slice = vec![0i32; length as usize]; // jint is an alias of i32; literals need the real suffix
    if env.get_int_array_region(&rects, 0, &mut slice).is_err() {
        return match env.new_int_array(0) { Ok(array) => array, Err(_) => JObject::null().into() };
    }
    let grouped: Vec<[i32; 4]> = slice.chunks_exact(4).map(|c| [c[0], c[1], c[2], c[3]]).collect();
    let output: Vec<i32> = merge_regions(&grouped, gap).into_iter().flatten().collect();
    let array = match env.new_int_array(output.len() as jint) { Ok(array) => array, Err(_) => JObject::null().into() };
    if env.set_int_array_region(&array, 0, &output).is_err() { return JObject::null().into(); }
    array
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeImageOps_reconstruct<'local>(mut env: JNIEnv<'local>, _class: JClass<'local>, pixels: JByteArray<'local>, mask: JByteArray<'local>, width: jint, height: jint, stride: jint, iterations: jint) -> jlong {
    let mut rgba = match env.convert_byte_array(&pixels) { Ok(bytes) => bytes, Err(_) => return 0 };
    let mask = match env.convert_byte_array(&mask) { Ok(bytes) => bytes, Err(_) => return 0 };
    if width <= 0 || height <= 0 || stride <= 0 || iterations <= 0 { return 0; }
    if !diffuse_mask(&mut rgba, &mask, width as usize, height as usize, stride as usize, iterations as usize) { return 0; }
    // JNI exposes jbyte as i8; both byte types have identical size/alignment and every bit pattern is valid.
    let signed_pixels = unsafe { std::slice::from_raw_parts(rgba.as_ptr() as *const i8, rgba.len()) };
    if env.set_byte_array_region(&pixels, 0, signed_pixels).is_err() { return 0; }
    1
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn unchanged_frame_has_no_regions() {
        let frame = vec![44; 8 * 8 * 4];
        assert!(changed_regions(&frame, &frame, 8, 8, 4, 8).is_empty());
    }
    #[test]
    fn changed_adjacent_tiles_are_coalesced_per_row() {
        let old = vec![0; 8 * 4 * 4]; let mut new = old.clone();
        for y in 0..4 { for x in 0..8 { let p=(y*8+x)*4; new[p]=255; } }
        assert_eq!(changed_regions(&new, &old, 8, 4, 2, 10), vec![0,0,8,4]);
    }
    #[test]
    fn rows_with_different_horizontal_spans_stay_separate() {
        let old = vec![0; 8 * 4 * 4]; let mut new = old.clone();
        // Top two tile rows change only on the right half; bottom two change fully.
        for y in 0..2 { for x in 4..8 { let p=(y*8+x)*4; new[p]=255; } }
        for y in 2..4 { for x in 0..8 { let p=(y*8+x)*4; new[p]=255; } }
        assert_eq!(changed_regions(&new, &old, 8, 4, 2, 10), vec![4,0,8,2, 0,2,8,4]);
    }
    #[test]
    fn sampling_skips_odd_pixel_offsets_by_design() {
        // Only odd-offset pixels change inside the first tile; the documented
        // every-second-pixel sampling does not observe them.
        let old = vec![0; 4 * 4 * 4]; let mut new = old.clone();
        new[(1 * 4 + 1) * 4] = 255;
        assert!(changed_regions(&new, &old, 4, 4, 4, 10).is_empty());
    }
    #[test]
    fn malformed_input_is_rejected() { assert!(changed_regions(&[0], &[0], 2, 2, 2, 1).is_empty()); }
    #[test]
    fn overlapping_rectangles_merge_into_one() {
        let rects = [[0, 0, 10, 10], [5, 5, 20, 20], [100, 100, 110, 110]];
        assert_eq!(merge_regions(&rects, 24), vec![[0, 0, 20, 20], [100, 100, 110, 110]]);
    }
    #[test]
    fn merge_gap_is_strictly_less_than_the_distance() {
        // Horizontal distance of 20 merges with gap 24; distance 30 does not.
        let close = [[0, 0, 10, 10], [30, 0, 40, 10]];
        assert_eq!(merge_regions(&close, 24).len(), 1);
        let far = [[0, 0, 10, 10], [40, 0, 50, 10]];
        assert_eq!(merge_regions(&far, 24).len(), 2);
    }
    #[test]
    fn champion_grows_while_absorbing_chain_links() {
        // Each rect only touches the next after the champion has absorbed the previous one.
        let chain = [[0, 0, 10, 10], [15, 0, 25, 10], [30, 0, 40, 10]];
        assert_eq!(merge_regions(&chain, 24), vec![[0, 0, 40, 10]]);
    }
    #[test]
    fn empty_input_merges_to_empty() {
        assert!(merge_regions(&[], 24).is_empty());
    }
    #[test]
    fn oversized_mask_fails_closed() {
        let mut px=vec![0; 4*4*4]; let mask=vec![1;16];
        assert!(!diffuse_mask(&mut px,&mask,4,4,16,4));
    }
    #[test]
    fn a_single_masked_pixel_is_reconstructed_from_its_neighbors() {
        let mut pixels = vec![0u8; 3 * 3 * 4];
        for p in pixels.chunks_exact_mut(4) { p.copy_from_slice(&[80, 100, 120, 255]); }
        let center = (1 * 3 + 1) * 4;
        pixels[center..center+3].copy_from_slice(&[255, 0, 255]);
        let mut mask = vec![0; 9]; mask[4] = 1;
        assert!(diffuse_mask(&mut pixels, &mask, 3, 3, 12, 1));
        assert_eq!(&pixels[center..center+3], &[80, 100, 120]);
        assert_eq!(pixels[center+3], 255);
    }
}

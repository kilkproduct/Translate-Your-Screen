//! JNI surface for the translation engine, consumed by
//! `com.translatescreen.pipeline.NativeEngine`. Handles are opaque pointers
//! to an `EngineHandle`; every entry point converts Rust errors and panics
//! into `IllegalArgumentException` so Kotlin can surface the message.

use crate::config;
use crate::engine::{probe_marian, MarianEngine};
use crate::legacy::{LegacyEngine, LEGACY_BACKEND};
use jni::objects::{JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;
use std::any::Any;
use std::path::Path;

enum EngineHandle {
    Marian(MarianEngine),
    Legacy(LegacyEngine),
}

fn read_str(env: &mut JNIEnv, value: JString) -> Result<String, String> {
    env.get_string(&value)
        .map(|s| s.into())
        .map_err(|e| format!("string argument: {e}"))
}

fn throw_iae(env: &mut JNIEnv, message: &str) {
    let _ = env.throw_new("java/lang/IllegalArgumentException", message);
}

fn panic_message(payload: Box<dyn Any + Send>) -> String {
    if let Some(s) = payload.downcast_ref::<&str>() {
        (*s).to_string()
    } else if let Some(s) = payload.downcast_ref::<String>() {
        s.clone()
    } else {
        "native engine panicked".to_string()
    }
}

/// Points ort's dynamic loader at the libonnxruntime.so shipped by the
/// onnxruntime-android AAR. Must run before the first ORT use.
fn set_dylib_path(dylib: &str) -> Result<(), String> {
    if dylib.trim().is_empty() {
        return Err("libonnxruntime path is empty".into());
    }
    if !Path::new(dylib).exists() {
        return Err(format!("libonnxruntime not found at {dylib}"));
    }
    // Safe in edition 2021; the value is constant for the process lifetime.
    std::env::set_var("ORT_DYLIB_PATH", dylib);
    Ok(())
}

fn create_impl(pack_dir: &str, dylib: &str, num_threads: i32) -> Result<EngineHandle, String> {
    set_dylib_path(dylib)?;
    let dir = Path::new(pack_dir);
    match config::pack_format(dir)?.as_str() {
        config::MARIAN_FORMAT => Ok(EngineHandle::Marian(MarianEngine::new(dir, num_threads)?)),
        config::LEGACY_FORMAT => Ok(EngineHandle::Legacy(LegacyEngine::new(dir)?)),
        other => Err(format!("unsupported pack format {other:?}")),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeEngine_engineCreate<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pack_dir: JString<'local>,
    dylib_path: JString<'local>,
    num_threads: jint,
) -> jlong {
    let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
        || -> Result<EngineHandle, String> {
            let pack_dir = read_str(&mut env, pack_dir)?;
            let dylib = read_str(&mut env, dylib_path)?;
            create_impl(&pack_dir, &dylib, num_threads)
        },
    ));
    match outcome {
        Ok(Ok(handle)) => Box::into_raw(Box::new(handle)) as jlong,
        Ok(Err(message)) => {
            throw_iae(&mut env, &message);
            0
        }
        Err(payload) => {
            throw_iae(&mut env, &panic_message(payload));
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeEngine_engineTranslate<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
    text: JString<'local>,
) -> jstring {
    let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
        || -> Result<String, String> {
        if handle == 0 {
            return Err("engine handle is closed".to_string());
        }
        let text = read_str(&mut env, text)?;
        // Safety: the handle comes from engineCreate and Kotlin never
        // double-closes (the reference is nulled on close).
        let engine = unsafe { &mut *(handle as *mut EngineHandle) };
        let json = match engine {
            EngineHandle::Marian(marian) => {
                let result = marian.translate(&text)?;
                serde_json::json!({
                    "text": result.text,
                    "encodeMs": result.encode_ms,
                    "beamMs": result.beam_ms,
                    "steps": result.steps,
                    "sourceTokens": result.source_tokens,
                    "outputTokens": result.output_tokens,
                })
            }
            EngineHandle::Legacy(legacy) => {
                let translated = legacy.translate(&text)?;
                serde_json::json!({
                    "text": translated,
                    "encodeMs": 0,
                    "beamMs": 0,
                    "steps": 0,
                    "sourceTokens": 0,
                    "outputTokens": 0,
                })
            }
        };
        serde_json::to_string(&json).map_err(|e| format!("result encoding: {e}"))
    }));
    match outcome {
        Ok(Ok(json)) => match env.new_string(json) {
            Ok(value) => value.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Ok(Err(message)) => {
            throw_iae(&mut env, &message);
            std::ptr::null_mut()
        }
        Err(payload) => {
            throw_iae(&mut env, &panic_message(payload));
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeEngine_engineClose<'local>(
    env: JNIEnv<'local>,
    _class: JClass<'local>,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // Safety: inverse of engineCreate's into_raw; Kotlin nulls its
        // reference after close, so each handle is dropped at most once.
        drop(unsafe { Box::from_raw(handle as *mut EngineHandle) });
    }));
    let _ = env;
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeEngine_probeMarian<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pack_dir: JString<'local>,
    dylib_path: JString<'local>,
) -> jstring {
    let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
        || -> Result<String, String> {
            let pack_dir = read_str(&mut env, pack_dir)?;
            let dylib = read_str(&mut env, dylib_path)?;
            set_dylib_path(&dylib)?;
            probe_marian(Path::new(&pack_dir))
        },
    ));
    match outcome {
        Ok(Ok(json)) => match env.new_string(json) {
            Ok(value) => value.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Ok(Err(message)) => {
            throw_iae(&mut env, &message);
            std::ptr::null_mut()
        }
        Err(payload) => {
            throw_iae(&mut env, &panic_message(payload));
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_translatescreen_pipeline_NativeEngine_probeLegacy<'local>(
    mut env: JNIEnv<'local>,
    _class: JClass<'local>,
    pack_dir: JString<'local>,
    dylib_path: JString<'local>,
    input_ids_name: JString<'local>,
    attention_mask_name: JString<'local>,
    output_logits_name: JString<'local>,
) -> jstring {
    let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
        || -> Result<String, String> {
            let pack_dir = read_str(&mut env, pack_dir)?;
            let dylib = read_str(&mut env, dylib_path)?;
            let input_ids = read_str(&mut env, input_ids_name)?;
            let attention = read_str(&mut env, attention_mask_name)?;
            let logits = read_str(&mut env, output_logits_name)?;
            set_dylib_path(&dylib)?;
            // Full load validates vocab + graph contract against the pack's
            // declared names (LegacyEngine::new enforces the exact input set).
            let engine = LegacyEngine::new(Path::new(&pack_dir))?;
            let declared = engine.declared_names();
            if declared != (input_ids.as_str(), attention.as_str(), logits.as_str()) {
                return Err("ONNX graph names do not match the pack contract".to_string());
            }
            Ok(LEGACY_BACKEND.to_string())
        },
    ));
    match outcome {
        Ok(Ok(backend)) => match env.new_string(backend) {
            Ok(value) => value.into_raw(),
            Err(_) => std::ptr::null_mut(),
        },
        Ok(Err(message)) => {
            throw_iae(&mut env, &message);
            std::ptr::null_mut()
        }
        Err(payload) => {
            throw_iae(&mut env, &panic_message(payload));
            std::ptr::null_mut()
        }
    }
}

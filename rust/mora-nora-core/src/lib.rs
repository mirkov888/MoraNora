//! Mora Nora Rust core.
//! Clone fitur Nora (SNS browser) ditulis ulang: registry SNS, pembersih
//! parameter tracking, pencocok host iklan, sanitasi nama file unduhan.
//! Pure functions, unit-tested; JNI wrappers di bawah (Android).

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Sns {
    pub id: &'static str,
    pub name: &'static str,
    pub home: &'static str,
    pub host: &'static str,
}

pub const SNS_LIST: &[Sns] = &[
    Sns { id: "facebook", name: "Facebook", home: "https://m.facebook.com/", host: "facebook.com" },
    Sns { id: "instagram", name: "Instagram", home: "https://www.instagram.com/", host: "instagram.com" },
    Sns { id: "threads", name: "Threads", home: "https://www.threads.net/", host: "threads.net" },
    Sns { id: "x", name: "X", home: "https://x.com/", host: "x.com" },
    Sns { id: "reddit", name: "Reddit", home: "https://www.reddit.com/", host: "reddit.com" },
    Sns { id: "tiktok", name: "TikTok", home: "https://www.tiktok.com/", host: "tiktok.com" },
    Sns { id: "bluesky", name: "Bluesky", home: "https://bsky.app/", host: "bsky.app" },
    Sns { id: "linkedin", name: "LinkedIn", home: "https://www.linkedin.com/", host: "linkedin.com" },
    Sns { id: "pinterest", name: "Pinterest", home: "https://www.pinterest.com/", host: "pinterest.com" },
    Sns { id: "tumblr", name: "Tumblr", home: "https://www.tumblr.com/", host: "tumblr.com" },
    Sns { id: "vk", name: "VK", home: "https://vk.com/", host: "vk.com" },
    Sns { id: "xueqiu", name: "Xueqiu", home: "https://xueqiu.com/", host: "xueqiu.com" },
];

pub fn sns_by_host(host: &str) -> Option<&'static Sns> {
    let h = host.trim().to_ascii_lowercase();
    SNS_LIST.iter().find(|s| h == s.host || h.ends_with(&format!(".{}", s.host)))
}

// Hanya parameter tracking yang tidak ambigu. Kunci generik seperti
// "s", "t", "si", "feature" TIDAK dibuang: di banyak situs itu token
// sesi/tanda tangan, membuangnya bikin login gagal / logout sendiri.
const TRACKING_PARAMS: &[&str] = &[
    "fbclid", "gclid", "dclid", "msclkid", "igshid", "igsh",
    "ref_src", "ref_url", "mc_cid", "mc_eid", "_ga", "yclid",
    "twclid", "ttclid", "li_fat_id", "mibextid", "rdt_cid", "share_id",
];

fn is_tracking(key: &str) -> bool {
    let k = key.to_ascii_lowercase();
    k.starts_with("utm_") || TRACKING_PARAMS.contains(&k.as_str())
}

/// Buang parameter tracking dari URL, pertahankan sisanya + fragment.
pub fn clean_url(url: &str) -> String {
    let (before_frag, frag) = match url.split_once('#') {
        Some((a, b)) => (a, Some(b)),
        None => (url, None),
    };
    let (base, query) = match before_frag.split_once('?') {
        Some((a, b)) => (a, Some(b)),
        None => (before_frag, None),
    };
    let mut out = base.to_string();
    if let Some(q) = query {
        let kept: Vec<&str> = q
            .split('&')
            .filter(|p| !p.is_empty())
            .filter(|p| !is_tracking(p.split('=').next().unwrap_or("")))
            .collect();
        if !kept.is_empty() {
            out.push('?');
            out.push_str(&kept.join("&"));
        }
    }
    if let Some(f) = frag {
        if !f.is_empty() {
            out.push('#');
            out.push_str(f);
        }
    }
    out
}

/// Host iklan/tracker umum (subset EasyList/EasyPrivacy, diperluas via
/// blocklist unduhan di shell). Suffix match per label.
const AD_HOSTS: &[&str] = &[
    "doubleclick.net", "googlesyndication.com", "googleadservices.com",
    "googletagmanager.com", "google-analytics.com", "connect.facebook.net",
    "ads-twitter.com", "analytics.twitter.com", "ads.linkedin.com",
    "px.ads.linkedin.com", "analytics.tiktok.com", "ads.tiktok.com",
    "graph.facebook.com", "an.facebook.com", "ads.reddit.com",
    "out.reddit.com", "scorecardresearch.com", "quantserve.com",
    "amazon-adsystem.com", "adservice.google.com", "pagead2.googlesyndication.com",
];

pub fn is_ad_host(host: &str) -> bool {
    let h = host.trim().trim_end_matches('.').to_ascii_lowercase();
    if h.is_empty() {
        return false;
    }
    // Jangan blokir host SNS sendiri (graph.facebook.com pengecualian di daftar).
    AD_HOSTS.iter().any(|a| h == *a || h.ends_with(&format!(".{a}")))
}

/// Nama file unduhan aman: buang karakter path/kontrol, batasi panjang.
pub fn sanitize_filename(name: &str, fallback: &str) -> String {
    let cleaned: String = name
        .chars()
        .map(|c| if c.is_control() || "/\\:*?\"<>|".contains(c) { '_' } else { c })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.').trim();
    let base = if trimmed.is_empty() { fallback } else { trimmed };
    base.chars().take(120).collect()
}

/// CSS sembunyi prompt login / buka aplikasi (mode anonim), per SNS.
pub fn anonymous_css(sns_id: &str) -> &'static str {
    match sns_id {
        "instagram" | "threads" => {
            "div[role='dialog'],a[href*='/accounts/login']{display:none!important}"
        }
        "facebook" => "#login_form,.login_form,[data-testid='royal_login_form']{display:none!important}",
        "x" => "a[href='/login'],a[href='/i/flow/login']{display:none!important}",
        "tumblr" => ".signup-bar,.login-bar{display:none!important}",
        _ => "",
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn registry_lengkap() {
        assert_eq!(SNS_LIST.len(), 12);
        assert_eq!(sns_by_host("m.facebook.com").unwrap().id, "facebook");
        assert_eq!(sns_by_host("www.tiktok.com").unwrap().id, "tiktok");
        assert!(sns_by_host("example.com").is_none());
    }

    #[test]
    fn clean_tracking() {
        assert_eq!(
            clean_url("https://x.com/a/status/1?s=20&t=abc&utm_source=share"),
            "https://x.com/a/status/1?s=20&t=abc"
        );
        assert_eq!(
            clean_url("https://www.instagram.com/p/ABC/?igshid=xyz&hl=id#frag"),
            "https://www.instagram.com/p/ABC/?hl=id#frag"
        );
        assert_eq!(clean_url("https://example.com/?q=rust"), "https://example.com/?q=rust");
    }

    #[test]
    fn ad_hosts() {
        assert!(is_ad_host("pagead2.googlesyndication.com"));
        assert!(is_ad_host("connect.facebook.net"));
        assert!(!is_ad_host("www.instagram.com"));
        assert!(!is_ad_host(""));
    }

    #[test]
    fn filename_aman() {
        assert_eq!(sanitize_filename("a/b:c.mp4", "video.mp4"), "a_b_c.mp4");
        assert_eq!(sanitize_filename("  ", "video.mp4"), "video.mp4");
    }
}

// ---- JNI (no external crates; raw JNI types) ----
#[cfg(target_os = "android")]
mod jni {
    use super::*;
    use std::ffi::{CStr, CString};
    use std::os::raw::{c_char, c_void};

    type JNIEnv = c_void;
    type JClass = *mut c_void;
    type JString = *mut c_void;

    // JNIEnv vtable indices (jni.h): NewStringUTF=167, GetStringUTFChars=169,
    // ReleaseStringUTFChars=170.
    unsafe fn vtable(env: *mut JNIEnv) -> *const *const c_void {
        *(env as *const *const *const c_void)
    }
    unsafe fn jstring(env: *mut JNIEnv, s: JString) -> String {
        if s.is_null() {
            return String::new();
        }
        let get: extern "C" fn(*mut JNIEnv, JString, *mut u8) -> *const c_char =
            std::mem::transmute(*vtable(env).add(169));
        let rel: extern "C" fn(*mut JNIEnv, JString, *const c_char) =
            std::mem::transmute(*vtable(env).add(170));
        let ptr = get(env, s, std::ptr::null_mut());
        if ptr.is_null() {
            return String::new();
        }
        let out = CStr::from_ptr(ptr).to_string_lossy().into_owned();
        rel(env, s, ptr);
        out
    }
    unsafe fn new_jstring(env: *mut JNIEnv, s: &str) -> JString {
        let new_fn: extern "C" fn(*mut JNIEnv, *const c_char) -> JString =
            std::mem::transmute(*vtable(env).add(167));
        match CString::new(s) {
            Ok(c) => new_fn(env, c.as_ptr()),
            Err(_) => std::ptr::null_mut(),
        }
    }

    #[no_mangle]
    pub extern "C" fn Java_com_mora_nora_RustCore_nativeCleanUrl(
        env: *mut JNIEnv,
        _cls: JClass,
        url: JString,
    ) -> JString {
        unsafe {
            let cleaned = clean_url(&jstring(env, url));
            new_jstring(env, &cleaned)
        }
    }

    #[no_mangle]
    pub extern "C" fn Java_com_mora_nora_RustCore_nativeIsAdHost(
        env: *mut JNIEnv,
        _cls: JClass,
        host: JString,
    ) -> u8 {
        unsafe { u8::from(is_ad_host(&jstring(env, host))) }
    }

    #[no_mangle]
    pub extern "C" fn Java_com_mora_nora_RustCore_nativeSnsCount(
        _env: *mut JNIEnv,
        _cls: JClass,
    ) -> i32 {
        SNS_LIST.len() as i32
    }
}

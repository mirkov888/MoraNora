package com.mora.nora

data class Sns(val id: String, val name: String, val home: String)

val SNS_LIST = listOf(
    Sns("facebook", "Facebook", "https://m.facebook.com/"),
    Sns("instagram", "Instagram", "https://www.instagram.com/"),
    Sns("threads", "Threads", "https://www.threads.net/"),
    Sns("x", "X", "https://x.com/"),
    Sns("reddit", "Reddit", "https://www.reddit.com/"),
    Sns("tiktok", "TikTok", "https://www.tiktok.com/"),
    Sns("bluesky", "Bluesky", "https://bsky.app/"),
    Sns("linkedin", "LinkedIn", "https://www.linkedin.com/"),
    Sns("pinterest", "Pinterest", "https://www.pinterest.com/"),
    Sns("tumblr", "Tumblr", "https://www.tumblr.com/"),
    Sns("vk", "VK", "https://vk.com/"),
    Sns("xueqiu", "Xueqiu", "https://xueqiu.com/"),
)

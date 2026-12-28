package com.ai.assistance.koisuru.musicdemo

/** Host-to-player catalog lookup used to let the persona judge real search candidates. */
internal object MusicCatalogContract {
    const val AUTHORITY = "com.ai.assistance.koisuru.musicdemo.catalog"
    const val HOST_PACKAGE = "com.ai.assistance.koisuru"
    const val SEARCH_CANDIDATES = "search_candidates"
    const val MAX_RESULTS = 24
}

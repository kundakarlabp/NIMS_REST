package org.kundakarlab.nimsfastsummarymobile

enum class AppState {
    NEED_HELPER_SETTINGS,
    HELPER_READY,
    NIMS_LOGIN,
    REPORT_PAGE_READY,
    MAPPING_DISCOVERED,
    FETCHING,
    SUMMARY_READY,
    ERROR
}

enum class FetchPhase {
    IDLE,
    FETCHING_REST,
    FETCHING_PDFS,
    PARSING,
    READY,
    ERROR
}

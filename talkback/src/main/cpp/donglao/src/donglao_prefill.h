#pragma once

enum dl_prefill_metric {
    DL_SETUP,
    DL_QKV,
    DL_OUTPUT,
    DL_EXPAND,
    DL_REDUCE,
    DL_ATTENTION,
    DL_ACTIVATION,
    DL_OTHER,
    DL_PACKED_CALLS,
    DL_METRICS
};

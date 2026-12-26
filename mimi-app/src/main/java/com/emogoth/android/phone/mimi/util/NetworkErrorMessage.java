package com.emogoth.android.phone.mimi.util;

import androidx.annotation.StringRes;

import com.emogoth.android.phone.mimi.R;
import com.emogoth.android.phone.mimi.site.SiteChecks;
import com.emogoth.android.phone.mimi.site.SiteRemovedException;

public final class NetworkErrorMessage {
    private NetworkErrorMessage() {
    }

    @StringRes
    public static int resourceFor(Throwable throwable) {
        if (SiteChecks.find(throwable) != null) {
            return R.string.site_check_needed;
        }
        if (throwable instanceof SiteRemovedException) {
            return R.string.site_not_in_app;
        }
        switch (NetworkError.from(throwable).getKind()) {
            case NOT_FOUND:
                return R.string.error_404;
            case RATE_LIMITED:
                return R.string.network_error_rate_limited;
            case TIMEOUT:
                return R.string.network_error_timeout;
            case CONNECTION:
                return R.string.network_error_connection;
            case TLS:
                return R.string.network_error_tls;
            case SERVER:
                return R.string.network_error_server;
            case INVALID_RESPONSE:
                return R.string.network_error_invalid_response;
            case CLIENT:
                return R.string.network_error_request;
            case UNKNOWN:
            default:
                return R.string.unknown_error;
        }
    }
}

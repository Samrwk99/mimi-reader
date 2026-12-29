package com.emogoth.android.phone.mimi.util;

import java.io.IOException;

import okhttp3.Interceptor;
import okhttp3.Response;

/**
 * Serializes network requests to the read-only 4chan JSON API.
 * Static content and media use other hosts and are not throttled.
 */
public final class ApiRequestLimiter implements Interceptor {
    static final String API_HOST = "a.4cdn.org";
    static final long MIN_REQUEST_INTERVAL_MILLIS = 1_000L;

    private final Turns turns = new Turns(MIN_REQUEST_INTERVAL_MILLIS);

    @Override
    public Response intercept(Chain chain) throws IOException {
        if (isLimited(chain.request().url().host())) {
            turns.await(chain.call());
        }
        return chain.proceed(chain.request());
    }

    static boolean isLimited(String host) {
        return API_HOST.equalsIgnoreCase(host);
    }
}

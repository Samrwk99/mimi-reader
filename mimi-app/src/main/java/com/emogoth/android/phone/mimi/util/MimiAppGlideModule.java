package com.emogoth.android.phone.mimi.util;

import android.content.Context;

import androidx.annotation.NonNull;

import com.bumptech.glide.Glide;
import com.bumptech.glide.Registry;
import com.bumptech.glide.annotation.GlideModule;
import com.bumptech.glide.integration.okhttp3.OkHttpUrlLoader;
import com.bumptech.glide.load.model.GlideUrl;
import com.bumptech.glide.module.AppGlideModule;

import java.io.InputStream;

import okhttp3.Call;

@GlideModule
public final class MimiAppGlideModule extends AppGlideModule {
    @Override
    public void registerComponents(@NonNull Context context, @NonNull Glide glide, @NonNull Registry registry) {
        // Looked up per request because HttpClientFactory.reset() can replace the client.
        final Call.Factory imageCalls = request ->
                HttpClientFactory.getInstance().getImageClient().newCall(request);
        registry.replace(GlideUrl.class, InputStream.class, new OkHttpUrlLoader.Factory(imageCalls));
    }
}

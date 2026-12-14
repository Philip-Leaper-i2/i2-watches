package com.i2group.ps.watch;

import java.net.http.HttpClient;

final class WatchHttp {
    private WatchHttp() {
    }

    static HttpClient newClient(final WatchSettings settings) {
        return HttpClient.newBuilder()
                .connectTimeout(settings.requestTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }
}

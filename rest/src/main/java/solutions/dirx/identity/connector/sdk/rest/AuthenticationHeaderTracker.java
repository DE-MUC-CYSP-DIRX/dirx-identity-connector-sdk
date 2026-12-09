/*
 * Copyright 2026 Atos Secure Digital GmbH
 *
 * SPDX-License-Identifier: AGPL-3.0-only
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License, version 3,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package solutions.dirx.identity.connector.sdk.rest;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Tracks header writes performed by an authentication, including replacements with the same value. */
final class AuthenticationHeaderTracker implements HttpRequest.Builder {
    private final HttpRequest.Builder delegate;
    private final Set<String> headersWritten;

    AuthenticationHeaderTracker(HttpRequest.Builder delegate) {
        this(delegate, new HashSet<>());
    }

    private AuthenticationHeaderTracker(HttpRequest.Builder delegate, Set<String> headersWritten) {
        this.delegate = delegate;
        this.headersWritten = headersWritten;
    }

    Set<String> headersWritten() {
        return Set.copyOf(headersWritten);
    }

    @Override
    public HttpRequest.Builder uri(URI uri) {
        delegate.uri(uri);
        return this;
    }

    @Override
    public HttpRequest.Builder expectContinue(boolean enable) {
        delegate.expectContinue(enable);
        return this;
    }

    @Override
    public HttpRequest.Builder version(HttpClient.Version version) {
        delegate.version(version);
        return this;
    }

    @Override
    public HttpRequest.Builder header(String name, String value) {
        delegate.header(name, value);
        headersWritten.add(name.toLowerCase(Locale.ROOT));
        return this;
    }

    @Override
    public HttpRequest.Builder headers(String... headers) {
        delegate.headers(headers);
        for (int i = 0; i < headers.length; i += 2) {
            headersWritten.add(headers[i].toLowerCase(Locale.ROOT));
        }
        return this;
    }

    @Override
    public HttpRequest.Builder timeout(Duration duration) {
        delegate.timeout(duration);
        return this;
    }

    @Override
    public HttpRequest.Builder setHeader(String name, String value) {
        delegate.setHeader(name, value);
        headersWritten.add(name.toLowerCase(Locale.ROOT));
        return this;
    }

    @Override
    public HttpRequest.Builder GET() {
        delegate.GET();
        return this;
    }

    @Override
    public HttpRequest.Builder POST(HttpRequest.BodyPublisher body) {
        delegate.POST(body);
        return this;
    }

    @Override
    public HttpRequest.Builder PUT(HttpRequest.BodyPublisher body) {
        delegate.PUT(body);
        return this;
    }

    @Override
    public HttpRequest.Builder DELETE() {
        delegate.DELETE();
        return this;
    }

    @Override
    public HttpRequest.Builder method(String method, HttpRequest.BodyPublisher body) {
        delegate.method(method, body);
        return this;
    }

    @Override
    public HttpRequest build() {
        return delegate.build();
    }

    @Override
    public HttpRequest.Builder copy() {
        return new AuthenticationHeaderTracker(delegate.copy(), headersWritten);
    }
}

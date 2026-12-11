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

import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;

/** Bearer token authentication that reads the token from a file before every request. */
final class BearerTokenFile implements HttpAuthentication {

    // RFC 6750 b64token; also prevents header injection
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~+/-]+=*");

    private final Path file;
    private @Nullable SecretValue lastToken;

    BearerTokenFile(Path file) {
        this.file = Objects.requireNonNull(file, "file");
    }

    @Override
    public void apply(HttpRequest.Builder request) throws ConnectorException {
        SecretValue token = read();
        request.setHeader("Authorization", "Bearer " + token.reveal());
        if (lastToken != null) {
            lastToken.clear();
        }
        lastToken = token;
    }

    /** Repeats the request only if the file holds a different token than the one rejected. */
    @Override
    public boolean refresh() {
        try {
            SecretValue current = read();
            boolean changed = !current.equals(lastToken);
            current.clear();
            return changed;
        } catch (ConnectorException e) {
            return false;
        }
    }

    private SecretValue read() throws ConnectorException {
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    "cannot read the bearer token file " + file + ": " + e.getClass().getSimpleName(), e);
        }
        if (!TOKEN.matcher(content).matches()) {
            throw new ConnectorException(ErrorCode.CONFIGURATION,
                    "the bearer token file " + file + " does not contain a valid token");
        }
        return SecretValue.of(content);
    }
}

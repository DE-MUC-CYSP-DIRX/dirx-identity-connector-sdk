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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.ConnectionSettings;
import solutions.dirx.identity.connector.sdk.api.model.SecretValue;

class TlsSupportTest {

    @Test
    void returnsEmptyWhenNoStoresConfigured() throws ConnectorException {
        ConnectionSettings settings = ConnectionSettings.builder().url("https://example.com").build();
        assertTrue(TlsSupport.sslContext(settings).isEmpty());
    }

    @Test
    void loadsPkcs12TrustStoreAndKeyStore(@TempDir Path tempDir) throws Exception {
        Path storePath = tempDir.resolve("empty.p12");
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, "changeit".toCharArray());
        try (OutputStream out = Files.newOutputStream(storePath)) {
            ks.store(out, "changeit".toCharArray());
        }

        ConnectionSettings settings = ConnectionSettings.builder()
                .url("https://example.com")
                .keyStore(storePath.toString(), SecretValue.of("changeit"), null)
                .trustStore(storePath.toString(), SecretValue.of("changeit"))
                .build();
        assertTrue(TlsSupport.sslContext(settings).isPresent());
    }

    @Test
    void wrapsInvalidStoreAndMissingAliasAsConfigurationError(@TempDir Path tempDir) throws Exception {
        ConnectionSettings missing = ConnectionSettings.builder()
                .url("https://example.com")
                .trustStore(tempDir.resolve("does-not-exist.p12").toString(), SecretValue.of("changeit"))
                .build();
        ConnectorException e = assertThrows(ConnectorException.class, () -> TlsSupport.sslContext(missing));
        assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode());

        Path storePath = tempDir.resolve("empty.p12");
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, "changeit".toCharArray());
        try (OutputStream out = Files.newOutputStream(storePath)) {
            ks.store(out, "changeit".toCharArray());
        }
        ConnectionSettings badAlias = ConnectionSettings.builder()
                .url("https://example.com")
                .keyStore(storePath.toString(), SecretValue.of("changeit"), "nonexistent")
                .build();
        ConnectorException aliasErr = assertThrows(ConnectorException.class, () -> TlsSupport.sslContext(badAlias));
        assertEquals(ErrorCode.CONFIGURATION, aliasErr.getErrorCode());
    }
}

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

package solutions.dirx.identity.connector.sdk.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NonNull;
import org.junit.jupiter.api.Test;

import solutions.dirx.identity.connector.sdk.api.Connector;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.SearchRequest;
import solutions.dirx.identity.connector.sdk.api.config.ConnectorContext;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.ConnectorObject;
import solutions.dirx.identity.connector.sdk.api.model.Filters;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;
import solutions.dirx.identity.connector.sdk.api.model.Modification;
import solutions.dirx.identity.connector.sdk.api.spi.ConnectorRegistry;

class ConnectorTestKitTest {

    @Test
    void sharedStoreIsVisibleAcrossInstances() throws ConnectorException {
        var config = MapConnectorConfiguration.builder().property(InMemoryConnector.PROP_STORE, "shared").build();
        InMemoryConnector.clearStore("shared");
        try (ConnectorTestKit a = ConnectorTestKit.open(new InMemoryConnector(), config);
             ConnectorTestKit b = ConnectorTestKit.open(new InMemoryConnector(), config)) {
            a.create("user", Identifier.of("u1"), Attribute.of("cn", "One"));
            assertTrue(b.read("USER", Identifier.of("U1")).isPresent());
        } finally {
            InMemoryConnector.clearStore("shared");
        }
    }

    @Test
    void modificationsAndProjection() throws ConnectorException {
        try (ConnectorTestKit kit = ConnectorTestKit.open(new InMemoryConnector(),
                MapConnectorConfiguration.of(Map.of()))) {
            Identifier id = Identifier.of("g1");
            kit.create("group", id, Attribute.of("member", "a", "b"), Attribute.of("cn", "G"));
            kit.update("group", id, Modification.add("member", "c"), Modification.removeValues("member", "a"));
            assertEquals(List.of("b", "c"), kit.read("group", id).orElseThrow().attribute("member")
                    .orElseThrow().strings());
            kit.update("group", id, Modification.add("member", "b"));
            assertEquals(List.of("b", "c"), kit.read("group", id).orElseThrow().attribute("member")
                    .orElseThrow().strings());
            ConnectorException e = assertThrows(ConnectorException.class,
                    () -> kit.update("group", id, Modification.replace("member[value eq \"x\"]", "y")));
            assertEquals(ErrorCode.NO_SUCH_ATTRIBUTE, e.getErrorCode());
            kit.update("group", id, Modification.remove("member"));
            ConnectorObject group = kit.searchAll(SearchRequest.read("group", id)
                    .withAttributesToGet(java.util.Set.of("CN"))).getFirst();
            assertEquals(1, group.attributes().size());
            assertTrue(group.attribute("cn").isPresent());
            assertEquals(1, kit.search("group", Filters.present("cn")).size());
            assertTrue(kit.search("group", Filters.present("member")).isEmpty());
        }
    }

    @Test
    void unsupportedOperationIsReported() throws ConnectorException {
        Connector minimal = new Connector() {
            @Override
            public void init(@NonNull ConnectorContext context) {
                context.logger(getClass()).log(System.Logger.Level.INFO, "hello {0}", context.instanceName());
            }

            @Override
            public void close() {
            }
        };
        try (ConnectorTestKit kit = ConnectorTestKit.open(minimal, MapConnectorConfiguration.of(Map.of()))) {
            assertFalse(kit.supports(solutions.dirx.identity.connector.sdk.api.CreateOp.class));
            ConnectorException e = assertThrows(ConnectorException.class, kit::schema);
            assertEquals(ErrorCode.UNSUPPORTED_OPERATION, e.getErrorCode());
            assertTrue(kit.context().logContains("hello test"));
        }
    }

    @Test
    void inMemoryConnectorIsDiscoverable() {
        assertTrue(ConnectorRegistry.load(getClass().getClassLoader()).find("in-memory").isPresent());
    }

    @Test
    void inMemoryConnectorGuardsCookiesAndBinaryValues() throws ConnectorException {
        try (ConnectorTestKit kit = ConnectorTestKit.open(new InMemoryConnector(),
                MapConnectorConfiguration.of(Map.of()))) {
            ConnectorException neg = assertThrows(ConnectorException.class,
                    () -> kit.searchAll(SearchRequest.of("user", null).withPage(2, "-1")));
            assertEquals(ErrorCode.INVALID_REQUEST, neg.getErrorCode());

            Identifier id = Identifier.of("b1");
            kit.create("user", id, Attribute.of("photo", new byte[] {1, 2, 3}));
            kit.update("user", id, Modification.add("photo", new byte[] {1, 2, 3}));
            assertEquals(1, kit.read("user", id).orElseThrow().attribute("photo").orElseThrow().values().size());
            kit.update("user", id, Modification.remove("photo"));
            assertTrue(kit.read("user", id).orElseThrow().attribute("photo").isEmpty());
        }
    }

    @Test
    void inMemoryConnectorIsDiscoverableInJpmsModuleLayer() throws Exception {
        java.nio.file.Path[] modulePaths = {
                java.nio.file.Path.of(Connector.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(InMemoryConnector.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(Test.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(org.junit.platform.commons.JUnitException.class.getProtectionDomain().getCodeSource().getLocation().toURI()),
                java.nio.file.Path.of(org.opentest4j.AssertionFailedError.class.getProtectionDomain().getCodeSource().getLocation().toURI())
        };
        java.lang.module.ModuleFinder finder = java.lang.module.ModuleFinder.of(modulePaths);
        java.lang.module.Configuration cf = ModuleLayer.boot().configuration().resolveAndBind(
                finder, java.lang.module.ModuleFinder.of(),
                java.util.Set.of("solutions.dirx.identity.connector.sdk.api",
                        "solutions.dirx.identity.connector.sdk.test"));
        ModuleLayer layer = ModuleLayer.boot().defineModulesWithOneLoader(
                cf, ClassLoader.getPlatformClassLoader());
        Class<?> api = layer.findLoader("solutions.dirx.identity.connector.sdk.api")
                .loadClass(Connector.class.getName());
        List<String> providers = java.util.ServiceLoader.load(layer, api).stream()
                .map(p -> p.type().getName())
                .toList();
        assertTrue(providers.contains(InMemoryConnector.class.getName()));
    }
}

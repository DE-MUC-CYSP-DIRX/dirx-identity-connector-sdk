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

package solutions.dirx.identity.connector.sdk.flat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import solutions.dirx.identity.connector.sdk.api.ConnectorException;
import solutions.dirx.identity.connector.sdk.api.ErrorCode;
import solutions.dirx.identity.connector.sdk.api.config.MapConnectorConfiguration;
import solutions.dirx.identity.connector.sdk.api.model.Attribute;
import solutions.dirx.identity.connector.sdk.api.model.Identifier;

class FlatMembershipTest {

    private static final Identifier USER = Identifier.of("u1");

    private static FlatMembership memberships(String value) throws ConnectorException {
        return FlatMembership.create(MapConnectorConfiguration.of(Map.of(FlatMembership.MEMBERSHIPS, value)));
    }

    private static String describe(List<FlatMembership.GroupUpdate> updates) {
        return String.join(" ", updates.stream().map(u -> u.objectType() + ":" + u.group().value() + ":"
                + u.modifications().get(0).operation() + ":" + u.modifications().get(0).name() + "="
                + u.modifications().get(0).values().get(0)).toList());
    }

    @Test
    void createAddsTheMemberToEachGroup() throws ConnectorException {
        FlatMembership m = memberships("memberOf=Group/members.value");
        assertTrue(m.isMembership("MEMBEROF"));
        assertEquals("Group:g1:ADD:members.value=u1 Group:g2:ADD:members.value=u1",
                describe(m.forCreate(USER, List.of(Attribute.of("userName", "x"), Attribute.of("memberOf", "g1", "g2")))));
    }

    @Test
    void updateComputesTheChangePerGroup() throws ConnectorException {
        FlatMembership m = memberships("memberOf=Group/members.value");
        List<Attribute> current = List.of(Attribute.of("memberOf", "g1", "g2"));
        assertEquals("Group:g3:DELETE:members.value=u1 Group:g1:ADD:members.value=u1",
                describe(m.forUpdate(USER, List.of(FlatModification.delete("memberOf", "g3"),
                        FlatModification.delete("memberOf", "g1"), FlatModification.add("memberOf", "g1")), current)),
                "a later change of the same group wins");
        assertEquals("Group:g1:DELETE:members.value=u1 Group:g3:ADD:members.value=u1",
                describe(m.forUpdate(USER, List.of(FlatModification.replace("memberOf", "g2", "g3")), current)));
        assertEquals("Group:g1:DELETE:members.value=u1 Group:g2:DELETE:members.value=u1",
                describe(m.forUpdate(USER, List.of(FlatModification.delete("memberOf")), current)));
        assertEquals("Group:g2:ADD:members.value=u1",
                describe(m.forUpdate(USER, List.of(FlatModification.replace("memberOf", "g2")), List.of())),
                "without current values, REPLACE only adds");
        assertEquals(Set.of("memberOf"), m.requiredAttributes(List.of(FlatModification.add("memberOf", "g1"),
                FlatModification.replace("memberOf", "g2"), FlatModification.replace("title", "x"))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"memberOf", "memberOf=Group", "memberOf=/members.value", "=Group/members",
            "memberOf.value=Group/members.value", "memberOf=Group/members.value,memberof=Role/members.value"})
    void rejectsInvalidEntries(String value) {
        ConnectorException e = assertThrows(ConnectorException.class, () -> memberships(value));
        assertEquals(ErrorCode.CONFIGURATION, e.getErrorCode());
    }
}

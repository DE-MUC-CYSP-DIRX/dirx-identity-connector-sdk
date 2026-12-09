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

description = "DirX Identity Connector SDK - flat projection between the structured attribute model and flat names " +
        "(name.givenName, emails@work, hints) for hosts and flat-storage connectors."

dependencies {
    api(project(":dirx-dxi-connector-sdk-api"))
    implementation(libs.jackson.databind)
    testImplementation(project(":dirx-dxi-connector-sdk-scim"))
    testImplementation(project(":dirx-dxi-connector-sdk-test"))
    testImplementation(testFixtures(project(":dirx-dxi-connector-sdk-scim")))
}

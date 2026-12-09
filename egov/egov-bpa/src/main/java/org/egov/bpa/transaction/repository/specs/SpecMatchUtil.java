/*
 *    eGov  SmartCity eGovernance suite aims to improve the internal efficiency,transparency,
 *    accountability and the service delivery of the government  organizations.
 *
 *     Copyright (C) 2017  eGovernments Foundation
 *
 *     The updated version of eGov suite of products as by eGovernments Foundation
 *     is available at http://www.egovernments.org
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program. If not, see http://www.gnu.org/licenses/ or
 *     http://www.gnu.org/licenses/gpl.html .
 *
 *     In addition to the terms of the GPL license to be adhered to in using this
 *     program, the following additional terms are to be complied with:
 *
 *         1) All versions of this program, verbatim or modified must carry this
 *            Legal Notice.
 *            Further, all user interfaces, including but not limited to citizen facing interfaces,
 *            Urban Local Bodies interfaces, dashboards, mobile applications, of the program and any
 *            derived works should carry eGovernments Foundation logo on the top right corner.
 *
 *            For the logo, please refer http://egovernments.org/html/logo/egov_logo.png.
 *            For any further queries on attribution, including queries on brand guidelines,
 *            please contact contact@egovernments.org
 *
 *         2) Any misrepresentation of the origin of the material is prohibited. It
 *            is required that all modified versions of this material be marked in
 *            reasonable ways as different from the original version.
 *
 *         3) This license does not grant any rights to any user of the program
 *            with regards to rights under trademark law for use of the trade names
 *            or trademarks of eGovernments Foundation.
 *
 *   In case of any queries, you can reach eGovernments Foundation at contact@egovernments.org.
 *
 */

package org.egov.bpa.transaction.repository.specs;

import java.util.Date;

import org.egov.eis.entity.Assignment;

import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;

public final class SpecMatchUtil {

    private static final char ESCAPE = '\\';

    private SpecMatchUtil() {
        // static methods only
    }

    /**
     * Case-insensitive "contains" match. The value is bound as a parameter, and the LIKE wildcards
     * (<code>%</code>, <code>_</code>) and the escape character in the user's input are matched literally.
     */
    @SuppressWarnings("unchecked")
    public static Predicate contains(final CriteriaBuilder builder, final Expression<?> column, final String value) {
        final String escaped = value.trim().toLowerCase()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
        return builder.like(builder.lower((Expression<String>) column), "%" + escaped + "%", ESCAPE);
    }

    /**
     * Matches records whose workflow state is currently with an employee whose name contains the value. The employee
     * is the one assigned to the owner position on the state's last modified date, as shown in the result list.
     */
    public static Predicate currentOwnerContains(final CriteriaBuilder builder, final CriteriaQuery<?> query,
            final Path<?> state, final String value) {
        final Subquery<Long> subquery = query.subquery(Long.class);
        final Root<Assignment> assignment = subquery.from(Assignment.class);
        final Expression<Date> stateDate = builder.function("date", Date.class, state.get("lastModifiedDate"));
        subquery.select(assignment.<Long> get("id")).where(
                builder.equal(assignment.get("position").get("id"), state.get("ownerPosition").get("id")),
                builder.lessThanOrEqualTo(assignment.<Date> get("fromDate"), stateDate),
                builder.greaterThanOrEqualTo(assignment.<Date> get("toDate"), stateDate),
                contains(builder, assignment.get("employee").get("name"), value));
        return builder.exists(subquery);
    }
}

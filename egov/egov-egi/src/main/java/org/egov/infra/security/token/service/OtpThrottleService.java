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

package org.egov.infra.security.token.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * In-memory, per node limits for OTP generation and OTP verification. Keys are caller supplied identities
 * (for example a mobile number or user id prefixed with the service name).
 * <p>
 * Send limits: at most one OTP per cooldown and at most {@code maxSendsPerHour} per rolling hour.
 * Verify limits: {@code maxAttempts} consecutive failures lock the key for {@code lockMinutes}.
 * A value of 0 disables the matching check. Counters are lost on restart; replace the maps with a shared store
 * (Redis) if limits must hold across nodes.
 */
@Service
public class OtpThrottleService {

    private static final long HOUR_MILLIS = 60 * 60 * 1000L;
    private static final long MIN_WINDOW_MILLIS = 60 * 1000L;
    private static final int PURGE_THRESHOLD = 10000;

    private final long cooldownMillis;
    private final int maxSendsPerHour;
    private final int maxAttempts;
    private final long lockMillis;
    private final LongSupplier clock;

    private final Map<String, Deque<Long>> sends = new ConcurrentHashMap<>();
    private final Map<String, Failures> failures = new ConcurrentHashMap<>();

    @Autowired
    public OtpThrottleService(@Value("${otp.send.cooldown.seconds:60}") final int cooldownSeconds,
            @Value("${otp.send.max.per.hour:5}") final int maxSendsPerHour,
            @Value("${otp.verify.max.attempts:5}") final int maxAttempts,
            @Value("${otp.verify.lock.minutes:15}") final int lockMinutes) {
        this(cooldownSeconds, maxSendsPerHour, maxAttempts, lockMinutes, System::currentTimeMillis);
    }

    public OtpThrottleService(final int cooldownSeconds, final int maxSendsPerHour, final int maxAttempts,
            final int lockMinutes, final LongSupplier clock) {
        this.cooldownMillis = Math.max(0, cooldownSeconds) * 1000L;
        this.maxSendsPerHour = Math.max(0, maxSendsPerHour);
        this.maxAttempts = Math.max(0, maxAttempts);
        this.lockMillis = Math.max(0, lockMinutes) * 60 * 1000L;
        this.clock = clock;
    }

    /** Records a send and returns true, or returns false (nothing recorded) when the limits are exceeded. */
    public boolean tryAcquireSend(final String key) {
        final long now = clock.getAsLong();
        purgeIfLarge(now);
        final Deque<Long> history = sends.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (history) {
            while (!history.isEmpty() && now - history.peekFirst() >= HOUR_MILLIS)
                history.pollFirst();
            if (cooldownMillis > 0 && !history.isEmpty() && now - history.peekLast() < cooldownMillis)
                return false;
            if (maxSendsPerHour > 0 && history.size() >= maxSendsPerHour)
                return false;
            history.addLast(now);
            return true;
        }
    }

    /** Gives back the send recorded by {@link #tryAcquireSend} when the SMS could not be sent. */
    public void releaseSend(final String key) {
        final Deque<Long> history = sends.get(key);
        if (history != null)
            synchronized (history) {
                history.pollLast();
            }
    }

    public boolean isLocked(final String key) {
        if (maxAttempts == 0)
            return false;
        final Failures f = failures.get(key);
        if (f == null)
            return false;
        synchronized (f) {
            if (f.lockedUntil > clock.getAsLong())
                return true;
            if (f.lockedUntil != 0) {
                failures.remove(key, f);
            }
            return false;
        }
    }

    /** Counts a failed verification; returns true when this failure locked the key. */
    public boolean recordFailure(final String key) {
        if (maxAttempts == 0)
            return false;
        final long now = clock.getAsLong();
        final Failures f = failures.computeIfAbsent(key, k -> new Failures());
        synchronized (f) {
            if (f.lockedUntil > now)
                return false;
            if (f.lockedUntil != 0 || (f.count > 0 && now - f.lastFailure >= Math.max(lockMillis, MIN_WINDOW_MILLIS))) {
                // lock served, or the previous failures are old enough to be forgotten
                f.count = 0;
                f.lockedUntil = 0;
            }
            f.count++;
            f.lastFailure = now;
            if (f.count >= maxAttempts) {
                f.lockedUntil = now + Math.max(lockMillis, 1L);
                return true;
            }
            return false;
        }
    }

    public void reset(final String key) {
        failures.remove(key);
    }

    private void purgeIfLarge(final long now) {
        if (sends.size() > PURGE_THRESHOLD)
            for (final Iterator<Map.Entry<String, Deque<Long>>> it = sends.entrySet().iterator(); it.hasNext();) {
                final Deque<Long> history = it.next().getValue();
                synchronized (history) {
                    if (history.isEmpty() || now - history.peekLast() >= HOUR_MILLIS)
                        it.remove();
                }
            }
        if (failures.size() > PURGE_THRESHOLD)
            failures.values().removeIf(f -> {
                synchronized (f) {
                    return f.lockedUntil == 0 ? now - f.lastFailure >= Math.max(lockMillis, HOUR_MILLIS)
                            : f.lockedUntil <= now;
                }
            });
    }

    private static final class Failures {
        private int count;
        private long lockedUntil;
        private long lastFailure;
    }
}

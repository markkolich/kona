/*
 * Copyright (c) 2027 Mark S. Kolich
 * https://mark.koli.ch
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 */

package kona.components.views;

import kona.engine.dns.resolve.Resolver;
import kona.engine.hosts.EtcHosts;
import kona.engine.metrics.QueryLog;
import kona.engine.metrics.RateMeter;
import kona.engine.metrics.UpstreamMeter;

import java.util.List;

import static com.google.common.base.Preconditions.checkNotNull;

/* package */ record OverviewData(
        Resolver.Counters counters,
        RateMeter.Snapshot rate,
        RateMeter.Day day,
        List<UpstreamMeter.Day> upstreams,
        List<QueryLog.QueryEvent> events,
        EtcHosts hosts) {

    /* package */ OverviewData {
        checkNotNull(counters, "Counters cannot be null.");
        checkNotNull(rate, "Rate cannot be null.");
        checkNotNull(day, "Day cannot be null.");
        checkNotNull(upstreams, "Upstreams cannot be null.");
        checkNotNull(events, "Events cannot be null.");
        checkNotNull(hosts, "Hosts cannot be null.");
    }

}

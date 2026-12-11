# -*- coding: utf-8 -*-
"""ขุด flows ของ Taxsee: เวลา OrderAccept มือ, จังหวะ poll ลิสต์, ค่า auto-assignment"""
import sys, time, io as _io
sys.stdout = _io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')
from mitmproxy import io as mio

def body(fl, which):
    try:
        if which == 'req':
            return fl.request.get_text(strict=False) or ''
        r = fl.response
        return (r.get_text(strict=False) or '') if r else ''
    except Exception:
        return '<err>'

def dump(path):
    prev_poll = None
    poll_gaps = []
    poll_durs = []
    upd_durs = []
    accepts = []
    with open(path, 'rb') as f:
        for fl in mio.FlowReader(f).stream():
            try:
                if not hasattr(fl, 'request'):
                    continue
                url = fl.request.pretty_url
                low = url.lower()
                method = fl.request.method
                ts = getattr(fl, 'timestamp_start', None) or getattr(fl, 'timestamp_created', 0.0)
                resp = getattr(fl, 'response', None)
                dur = ((resp.timestamp_start - ts) * 1000.0) if resp is not None else -1.0
                if 'orderaccept' in low:
                    accepts.append((ts, dur, url))
                elif 'order-group/all/orders' in low:
                    if prev_poll is not None and ts - prev_poll < 120:
                        poll_gaps.append(ts - prev_poll)
                    prev_poll = ts
                    poll_durs.append(dur)
                elif 'updateex' in low:
                    upd_durs.append(dur)
                elif 'auto-assignment' in low or 'auto-list' in low or '/active' in low or 'template' in low:
                    print('AUTO %s %s dur=%.0fms' % (
                        time.strftime('%m-%d %H:%M:%S', time.localtime(ts)), method, dur))
                    print('   URL:', url[:160])
                    rb = body(fl, 'req')
                    if rb:
                        print('   req :', rb[:400].replace('\n', ' '))
                    sb = body(fl, 'resp')
                    if sb:
                        print('   resp:', sb[:700].replace('\n', ' '))
            except Exception as e:
                print('flow-err:', repr(e)[:80])
    print('===== %s =====' % path)
    if accepts:
        for ts, dur, u in accepts:
            print('ACCEPT %s dur=%.0fms %s' % (time.strftime('%m-%d %H:%M:%S', time.localtime(ts)), dur, u[:130]))
    if poll_gaps:
        import statistics
        print('list-poll: n=%d gap median=%.1fs mean=%.1fs min=%.1fs max=%.1fs' % (
            len(poll_gaps), statistics.median(poll_gaps), sum(poll_gaps)/len(poll_gaps),
            min(poll_gaps), max(poll_gaps)))
        print('list-poll duration: median=%.0fms max=%.0fms' % (
            sorted(poll_durs)[len(poll_durs)//2], max(poll_durs)))
    if upd_durs:
        print('UpdateEx duration: n=%d median=%.0fms max=%.0fms' % (
            len(upd_durs), sorted(upd_durs)[len(upd_durs)//2], max(upd_durs)))

for p in sys.argv[1:]:
    try:
        dump(p)
    except Exception as e:
        print('ERR', p, repr(e))

#!/usr/bin/env python3
"""Per-module advisory only. Feed chronological JSON events on stdin. No deployment rights."""
import json, sys

def pace(rows):
    levels, seen = {}, set()
    for x in rows:
        k, rev, event, step = (x[f] for f in ('module','commit','outcome','step'))
        if not k or not rev or step not in ('small','large') or event not in ('pass','regression','critical','infra','pending'):
            raise ValueError('invalid event')
        old = levels.setdefault(k, 0)
        if old < 0: continue
        if event in ('critical','regression'):
            levels[k] = -1 if event == 'critical' else 0
            seen.add((k,rev))
        elif event == 'pass' and (k,rev) not in seen and x.get('ci') is True and x.get('acceptance') is True and x.get('rollback') and x.get('evidence'):
            seen.add((k,rev))
            if step == 'small': levels[k] = max(old,min(2,old+1))
            elif old >= 2: levels[k] = 3
    return {k:dict(level=v,next={-1:'hold',0:'small',1:'small',2:'trial large',3:'large'}[v]) for k,v in levels.items()}

if __name__=='__main__':
    if '--self-test' in sys.argv:
        def e(i,step='small',outcome='pass',module='backup'):
            return dict(module=module,commit=str(i),step=step,outcome=outcome,ci=True,acceptance=True,evidence='fixture',rollback='base')
        a=[e(1),e(1),e(2,outcome='infra'),dict(e(2),acceptance=False)]
        assert pace(a)['backup']['level']==1
        a+=[e(2)];assert pace(a)['backup']['level']==2
        a+=[e(3,'large'),e(4,'large'),e(5,module='ui')];assert pace(a)['backup']['level']==3
        a+=[e(6,'large','regression')];assert pace(a)['backup']['level']==0 and pace(a)['ui']['level']==1
        a+=[e(7),e(8),e(9,'large','critical'),e(10)];assert pace(a)['backup']['level']==-1
        print('pace fixtures PASS')
    else: print(json.dumps(pace(json.load(sys.stdin)),indent=2))

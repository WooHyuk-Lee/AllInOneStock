"""No network or real operator files. Exercise the recovery profile and its evidence contract."""
import datetime as dt
import json
from pathlib import Path
import tempfile
import threading
import unittest
import uuid
from unittest.mock import Mock, patch

import paper_gate_b_permit as permit
import paper_gate_b_recovery as recovery


class Continuity(unittest.TestCase):
    def setUp(self):
        tmp=tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root=Path(tmp.name)
        self.previous,self.account,self.db=(str(uuid.uuid4()) for _ in range(3))
        (self.root/'ledger').mkdir()
        (self.root/'session').mkdir()
        self.millis=1_800_000_000_000
        instant=dt.datetime.fromtimestamp(self.millis/1000,dt.timezone.utc)
        self.day=instant.astimezone(permit.KST).date().isoformat()
        grant=dict(id=self.previous,account=self.account,mysqlUuid=self.db,image='fixture',jarSha256='fake',
                   start=(instant-dt.timedelta(seconds=2)).isoformat(),end=(instant+dt.timedelta(seconds=3)).isoformat(),
                   environment='REAL',policy='QUOTE_SIMULATION',market='KRX')
        self.prior=permit.multi_permit(grant,False)
        (self.root/'session/approval.json').write_text(json.dumps(self.prior))
        for name,value in [('mysql.uuid',self.db),('volumes.json','{}'),('stop-'+self.previous,''),
                           ('paper-'+self.previous+'.used','')]:
            (self.root/'ledger'/name).write_text(value)
        self.row=dict(id=1,k='old-key',s='005930',dir='BUY',qty=1,price=101,gross=101,fee=0,disposed=0,delta=0,
                      source='KIS',env='REAL',gen='old',v=1,r=self.millis,t=self.millis,d=self.millis,size=9,policy='QUOTE_SIMULATION')
        self.e,self.mount=recovery.new_attempt(self.root,self.previous,self.account,self.db,self.row,{})
        self.binding=json.loads((self.e/'baseline.json').read_bytes())
        self.counts={'TOKEN':1,'APPROVAL':1,'PRICE':2,'BOOK':2}
        self.state={'calls':self.counts,'connectionAttempts':1,'orderAttempts':0,'ready':True,'finished':True}

    def test_exact_profile_and_old_profile(self):
        limited=permit.multi_permit({},True)
        self.assertEqual((limited['quantity'],limited['maxFills'],limited['directions']),
                         (1,3,{'005930':['SELL'],'000660':['BUY','SELL']}))
        self.assertEqual(self.prior['maxFills'],4)
        self.assertEqual(self.prior['directions']['005930'],['BUY','SELL'])

    def test_stale_off_and_duplicate_attempt(self):
        (self.root/'session/off.json').touch()
        self.assertFalse((self.e/'off.json').exists())
        self.assertNotEqual(self.mount,self.root/'session')
        self.assertTrue((self.mount/'review.json').is_file())
        second,_=recovery.new_attempt(self.root,self.previous,self.account,self.db,self.row,{})
        self.assertNotEqual(second,self.e)
        self.e.joinpath('single-start').touch()
        with self.assertRaises(FileExistsError):self.watch()

    def test_substituted_session_directory(self):
        (self.root/'keys.private.properties').write_text('fixture')
        mounts=[dict(Destination=k,Source=str(self.root/v[0]),Type='bind',RW=v[2]) for k,v in permit.MOUNTS.items()]
        backend={'Mounts':mounts,'HostConfig':{}}
        with patch.object(permit,'OP',self.root):
            with self.assertRaises(SystemExit):permit.checked_mounts(backend,self.mount.relative_to(self.root))
            mounts[0]['Source']=str(self.mount)
            self.assertEqual(len(permit.checked_mounts(backend,self.mount.relative_to(self.root))),3)

    def test_issuer_checks_previous_key_and_binding(self):
        def verify(row,account=None,database=None):
            def sql(q):
                if 'JSON_OBJECT' in q:return json.dumps(row)
                return '2' if 'paper_quote_sessions' in q else '1'
            with patch.object(permit,'OP',self.root):
                permit.verify_resume(sql,self.previous,account or self.account,database or self.db,self.e.name,'fixture','fake')
        verify(self.row)
        for row,account,database in [(dict(self.row,k='other'),None,None),(self.row,str(uuid.uuid4()),None),
                                      (self.row,None,str(uuid.uuid4()))]:
            with self.assertRaises(SystemExit):verify(row,account,database)
        (self.root/'ledger'/('stop-'+self.previous)).unlink()
        with self.assertRaises(FileNotFoundError):verify(self.row)

    def test_full_ledger_and_frozen_prefix(self):
        sk=dict(self.row,id=2,k='second',gen='new',s='000660',price=201,gross=201)
        sa=dict(self.row,id=3,k='third',gen='new',dir='SELL',price=99,gross=99,disposed=101,delta=-2)
        sb=dict(sk,id=4,k='fourth',dir='SELL',price=199,gross=199,disposed=201,delta=-2)
        ledger=dict(fills=[self.row,sk,sa,sb],cash=49999996,positions={'005930':[0,0,-2],'000660':[0,0,-2]},
                    originalShares=0,originalCost=0,originalRealized=-2)
        check=lambda:recovery.reconcile_resume(self.binding,ledger,'new',self.day)
        self.assertEqual(check(),[sk,sa,sb])
        for field,value in [('k','different'),('gen','wrong')]:
            with patch.dict(self.row,{field:value}),self.assertRaises(ValueError):check()
        with patch.dict(sk,gen='old'),self.assertRaises(ValueError):check()
        with patch.dict(ledger,cash=0),self.assertRaises(ValueError):check()

    def watch(self,sample=None,receipt=None,clock=None,off=None):
        actions=[]
        def revoke():actions.append('stop')
        def restore():
            actions.append('off')
            return True if off is None else off()
        result=recovery.supervise(self.e,self.binding,sample or (lambda _:self.state),revoke,
                                  receipt or (lambda:{'calls':self.counts}),restore,**({'clock':clock} if clock else {}))
        self.assertEqual(actions,['stop','off'])
        return result

    def test_double_loss_and_shutdown_failure(self):
        with patch.object(recovery,'atomic_record',side_effect=PermissionError):
            result=self.watch(receipt=Mock(side_effect=TimeoutError))
        self.assertTrue(result['revoked'] and result['offVerified'])
        self.assertIsNone(result['finalCalls'])
        self.assertEqual(result['accounting'],'UNVERIFIED')

    def test_shutdown_response_missing(self):
        result=self.watch(receipt=lambda:None)
        self.assertEqual(result['lastObserved'],self.counts)
        self.assertIsNone(result['finalCalls'])

    def test_persistent_progress_failure_and_terminal_receipt(self):
        with patch.object(recovery,'atomic_record',side_effect=PermissionError):
            result=self.watch()
        self.assertEqual(result['reason'],'PermissionError')
        self.assertEqual(result['finalCalls'],self.counts)

    def test_budget_exhaustion(self):
        result=self.watch(sample=lambda _:dict(self.state,calls={'PRICE':3}))
        self.assertIn('budget',result['reason'])
        self.assertTrue(result['offVerified'])

    def test_excess_terminal_count_is_preserved(self):
        result=self.watch(receipt=lambda:{'calls':dict(self.counts,BOOK=3)})
        self.assertEqual(result['accounting'],'EXCEEDED')
        self.assertEqual(result['finalCalls']['BOOK'],3)

    def test_receipt_counter_regression(self):
        result=self.watch(receipt=lambda:{'calls':{}})
        self.assertEqual(result['accounting'],'UNVERIFIED')
        self.assertIsNone(result['finalCalls'])

    def test_timeout(self):
        result=self.watch(clock=Mock(side_effect=[0,600]))
        self.assertEqual(result['reason'],'TIME_LIMIT')
        self.assertFalse((self.e/'ready.json').exists())

    def test_off_verification_failure(self):
        result=self.watch(off=Mock(side_effect=OSError))
        self.assertFalse(result['offVerified'])
        self.assertFalse((self.e/'off.json').exists())

    @unittest.skipUnless(permit.os.name=='nt','Windows sharing semantics')
    def test_windows_short_and_persistent_lock(self):
        p=self.e/'progress.json'
        recovery.atomic_record(p,{'n':1})
        reader=p.open('rb')
        timer=threading.Timer(.1,reader.close)
        timer.start()
        try:recovery.atomic_record(p,{'n':2})
        finally:timer.join()
        with p.open('rb'),self.assertRaises(PermissionError):recovery.atomic_record(p,{'n':3})
        self.assertEqual(json.loads(p.read_bytes()),{'n':2})


if __name__=='__main__':
    unittest.main()

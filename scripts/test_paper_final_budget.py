import copy
import datetime as dt
import json
import tempfile
import unittest
import uuid
from pathlib import Path
from unittest.mock import Mock

import paper_final_budget as b
from paper_gate_b_permit import object_id


class ReviewedBudget(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name)
        self.l=self.root/"ledger";self.l.mkdir()
        self.old=self.root/"old";self.old.mkdir()
        self.s=self.root/str(uuid.uuid4());self.s.mkdir()
        self.id={"account":"synthetic","project":"isolated"}
        self.day="2026-12-11";self.t=int(dt.datetime.fromisoformat(self.day+"T14:10:00+09:00").timestamp()*1000)
        self.a=b.profile_caps("FINAL_LIVE_A")
        self.limits=dict(dailyCaps={k:v*2 for k,v in self.a.items()},spacingMillis=1000,authCooldownMillis=60000)
        self.rows=[[self.day,k,self.a[k],1,self.t-10000] for k in sorted(b.KINDS)]
        self.seal="a"*64
        self.oldpolicy=dict(caps=self.a,spacingMillis=1000,authCooldownMillis=60000)
        self.review=dict(format=1,seal=self.seal,identity=b.digest(b.canonical(self.id)),day=self.day,
            session=self.s.name,accountReconciled=True,exclusive=True,beforeWitness=b.witness(self.rows),
            oldPolicy=self.oldpolicy,newPolicy=b.policy(self.limits),reason="synthetic",checkedAt=self.t-1,
            expiresAt=self.t+5000,limitReference="https://apiportal.koreainvestment.com/",
            accountUsage={k:[u,t] for d,k,c,u,t in self.rows})
        (self.old/"final-transfer.used").write_text(self.seal)
        (self.root/"reviewed-provider-usage.json").write_text(json.dumps(dict(budgets=self.rows)))
        (self.l/"final-budget.sha256").write_text(b.witness(self.rows))
        (self.l/("budget-"+self.day+".json")).write_text(json.dumps(self.oldpolicy))
        self.save()
    def save(self):
        (self.s/"budget-review.json").write_text(json.dumps(self.review))
    def sql(self,q):
        if q==b.SELECT_ROWS:return "\n".join("\t".join(map(str,row)) for row in self.rows)
        self.assertIn("FOR UPDATE",q);self.assertNotIn("SET used_count",q)
        self.rows=[[d,k,self.limits["dailyCaps"][k],u,t] for d,k,c,u,t in self.rows]
    def apply(self,sql=None,apply=True):
        b.control(self.old,self.l,self.id,self.day,self.limits,self.s,sql or self.sql,object_id,self.t,apply,lambda:None)
    def test_success_and_duplicate(self):
        before=[(r[3],r[4]) for r in self.rows];self.apply();self.apply(apply=False)
        self.assertEqual([(r[3],r[4]) for r in self.rows],before)
        with self.assertRaises(ValueError):self.apply()
    def test_receipt_corruption(self):
        self.apply();p=next(self.l.glob("final-day-*"));doc=json.loads(p.read_text());doc["parent"]="b"*64;p.write_text(json.dumps(doc))
        with self.assertRaises(ValueError):self.apply(apply=False)
    def test_wrong_identity(self):
        self.id["account"]="another"
        with self.assertRaises(ValueError):self.apply()
    def test_usage_and_last_attempt_mismatch(self):
        for idx in (0,1):
            self.review["accountUsage"]["REST"][idx]-=1;self.save()
            with self.assertRaises(ValueError):self.apply()
            self.review["accountUsage"]["REST"][idx]+=1
    def test_witness(self):
        (self.l/"final-budget.sha256").write_text("0"*64)
        with self.assertRaises(ValueError):self.apply()
    def test_concurrent_issuer(self):
        with b.operator_lock(self.root,object_id):
            with self.assertRaises(OSError):
                with b.operator_lock(self.root,object_id):pass
    def test_crash_before_and_after_db(self):
        def crash(q):
            if q==b.SELECT_ROWS:return self.sql(q)
            self.sql(q);raise RuntimeError("lost commit response")
        with self.assertRaises(RuntimeError):self.apply(crash)
        with self.assertRaisesRegex(ValueError,"pending"):self.apply()
        self.assertTrue((self.l/"final-budget.pending").exists())
    def test_session_cap_profiles(self):
        self.assertEqual(b.profile_caps("FINAL_LIVE_A"),dict(TOKEN=1,APPROVAL=1,REST=4,CONNECT=2,REGISTER=12))
        self.assertEqual(b.profile_caps("FINAL_LIVE_B"),dict(TOKEN=1,APPROVAL=1,REST=4,CONNECT=1,REGISTER=6))
    def test_spacing_or_cap_reduction(self):
        self.limits["dailyCaps"]["REGISTER"]=1;self.review["newPolicy"]=b.policy(self.limits);self.save()
        with self.assertRaises(ValueError):self.apply()
    def test_expiry(self):
        self.t+=6000
        with self.assertRaises(ValueError):self.apply()
    def test_following_day_requires_separate_review(self):
        self.day="2026-12-14"
        with self.assertRaisesRegex(ValueError,"Missing reviewed day"):self.apply()

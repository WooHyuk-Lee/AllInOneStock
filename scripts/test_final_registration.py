"""Synthetic tests of the offline handoff, including rollback and unsafe operator inputs."""
import hashlib
import datetime as dt
import json
from pathlib import Path
import tempfile
import unittest
import uuid
from unittest.mock import Mock

import paper_final_registration as reg
from paper_gate_b_permit import object_id, day_limits, verify_legacy_schema


class FinalRegistrationTest(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root=Path(temp.name)
        self.old=self.root/"old"; self.old.mkdir()
        self.new=self.root/"new"; self.new.mkdir()
        self.day="2026-10-16"
        self.source=str(uuid.uuid4())
        self.identity=dict(project=reg.PROJECT,mysqlUuid=str(uuid.uuid4()),account=str(uuid.uuid4()),image="sha256:"+"a"*64,
                           frontendImage="sha256:"+"b"*64,jarSha256="c"*64,engine=["local","socket","engine"],
                           volumes={"mysql":"fixture-volume","redis":"fixture-cache"},hostLedger=list(object_id(self.new,True)),
                           operator=list(object_id(self.root,True)),providerKeyHash="d"*64)
        self.events={}
        for symbol,mask in zip(reg.SYMBOLS,(2,8)):
            h=reg.digest(f"REAL|{symbol}|GENESIS|1|{mask}|SYNTHETIC|40|30")
            self.events[symbol]=[[1,mask,"SYNTHETIC",40,30,h]]
            (self.old/f"restrictions-REAL-{symbol}.sha256").write_text(h)
        self.budgets=[[self.day,op,15,2,30] for op in sorted(reg.KINDS)]
        self.state=dict(sourceDb=self.source,providerKeyHash=self.identity["providerKeyHash"],events=self.events,
                        budgets=self.budgets,externalUsageReconciled=True,observationGaps="UNKNOWN")
        (self.old/"mysql.uuid").write_text(self.source)
        self.seal()

    def seal(self,initial=None):
        export=json.dumps(self.state).encode()
        (self.old/"final-control-export.json").write_bytes(export)
        doc=dict(format=1,sourceDb=self.source,reviewedDay=self.day,
                 target=self.identity,exportSha256=hashlib.sha256(export).hexdigest())
        if initial is not None:
            raw=json.dumps(initial).encode()
            (self.root/"reviewed-initial-baseline.json").write_bytes(raw)
            doc.update(format=2,initialReviewSha256=hashlib.sha256(raw).hexdigest())
        seal=json.dumps(doc).encode()
        (self.old/reg.SEAL).write_bytes(seal)
        (self.new.parent/"reviewed-final-handoff.json").write_text(json.dumps(dict(
            sourceLedger=list(object_id(self.old,True)),targetLedger=list(object_id(self.new,True)),
            sealSha256=hashlib.sha256(seal).hexdigest())))

    def source_query(self,q):
        if "@@server_uuid" in q:return self.source
        if "FROM paper_restriction_events" in q:
            return "\n".join("\t".join(map(str,r)) for r in self.events[next(s for s in reg.SYMBOLS if s in q)])
        return "\n".join("\t".join(map(str,r)) for r in [[self.day,op,15,2,30] for op in sorted(reg.KINDS)])

    def target_query(self,q):
        if q=="SELECT @@server_uuid":return self.identity["mysqlUuid"]
        if "COUNT(*) FROM paper_accounts" in q:return "1"
        if q.startswith("SELECT digest"):
            symbol=next(s for s in reg.SYMBOLS if s in q)
            return (self.new/f"restrictions-REAL-{symbol}.sha256").read_text()
        if "paper_quote_sessions WHERE environment" in q:return "1"
        return "0"

    def register(self,identity=None,first=True,sql=None):
        reg.registration(self.old,self.new,identity or self.identity,self.day,sql or self.target_query,object_id,first,self.source_query)

    def test_exact_binding_and_single_use(self):
        sql=Mock(side_effect=self.target_query)
        self.register(sql=sql)
        text=next(x.args[0] for x in sql.call_args_list if x.args[0].startswith("START TRANSACTION"))
        self.assertIn("paper_restriction_events",text);self.assertIn("paper_provider_budget",text)
        self.assertNotIn("paper_fills",text); self.assertNotIn("paper_accounts",text)
        self.register(first=False)
        with self.assertRaises(ValueError):self.register()

    def test_wrong_bindings(self):
        for key in self.identity:
            with self.subTest(key=key),self.assertRaises(ValueError):
                self.register({**self.identity,key:"different"})
        self.assertFalse(any(self.new.iterdir()))

    def test_open_or_reset_source(self):
        w=self.old/("restrictions-REAL-"+reg.SYMBOLS[0]+".sha256.open")
        w.touch()
        with self.assertRaises(ValueError):self.register()
        w.unlink()
        self.budgets[0][3]=0
        self.seal()
        with self.assertRaisesRegex(ValueError,"erase"):self.register()

    def test_empty_or_tampered_source(self):
        self.events[reg.SYMBOLS[0]][0][1]=0
        self.seal()
        with self.assertRaisesRegex(ValueError,"chain"):self.register()
        self.events[reg.SYMBOLS[0]]=[]
        self.seal()
        with self.assertRaisesRegex(ValueError,"Missing"):self.register()

    def test_failure_cannot_reenroll(self):
        def fail(q):
            if q.startswith("START"):raise RuntimeError("synthetic interruption")
            return self.target_query(q)
        with self.assertRaises(RuntimeError):self.register(sql=fail)
        with self.assertRaises(ValueError):self.register()
        self.assertTrue((self.new/"final-registration.pending").exists())

    def test_replacing_target_path_rejected(self):
        self.new.rename(self.root/"retained-ledger")
        self.new.mkdir()
        with self.assertRaisesRegex(ValueError,"filesystem"):self.register()

    def test_replacing_original_ledger_with_identical_files_rejected(self):
        import shutil
        retained=self.root/"retained-source"
        self.old.rename(retained);shutil.copytree(retained,self.old)
        with self.assertRaisesRegex(ValueError,"Independently reviewed"):self.register()

    def test_empty_source_budget_cannot_be_approved_by_empty_destination(self):
        def missing(q):
            return "" if "paper_provider_budget" in q else self.source_query(q)
        with self.assertRaisesRegex(ValueError,"reviewed provider day"):
            reg.registration(self.old,self.new,self.identity,self.day,self.target_query,object_id,True,missing)
        self.assertFalse(any(self.new.iterdir()))

    def test_matching_tip_cannot_hide_loss_of_an_earlier_revision(self):
        symbol=reg.SYMBOLS[0]
        parent=self.events[symbol][0][-1]
        tip=reg.digest(f"REAL|{symbol}|{parent}|2|2|SYNTHETIC|41|31")
        self.events[symbol].append([2,2,"SYNTHETIC",41,31,tip])
        (self.old/f"restrictions-REAL-{symbol}.sha256").write_text(tip)
        self.seal()
        def damaged(q):
            rows=self.source_query(q)
            return rows.splitlines()[-1] if "FROM paper_restriction_events" in q and symbol in q else rows
        with self.assertRaisesRegex(ValueError,"chain differs"):
            reg.registration(self.old,self.new,self.identity,self.day,self.target_query,object_id,True,damaged)
        self.assertFalse(any(self.new.iterdir()))

    def test_frozen_environment_must_have_consumed_and_revoked_each_prior_grant(self):
        sessions=self.root/"session";sessions.mkdir()
        ledger=self.root/"ledger";ledger.mkdir()
        sid=str(uuid.uuid4())
        (sessions/"approval.json").write_text(json.dumps({"grant":{"session":{"id":sid}}}))
        with self.assertRaises(FileNotFoundError):reg.check_previous_permits(self.root,object_id)
        (ledger/("paper-"+sid+".used")).touch()
        with self.assertRaises(FileNotFoundError):reg.check_previous_permits(self.root,object_id)
        (ledger/("stop-"+sid)).touch()
        reg.check_previous_permits(self.root,object_id)

    def test_profile_limits(self):
        d=dict(dailyCaps={op:30 for op in reg.KINDS},spacingMillis=1000,authCooldownMillis=60000,quantity=1,maxFills=0,connections=2)
        self.assertEqual(day_limits(json.dumps(d),"FINAL_LIVE_A"),d)
        with self.assertRaises(SystemExit):day_limits(json.dumps(d),"FINAL_LIVE_B")
        d.update(maxFills=4,connections=1)
        self.assertEqual(day_limits(json.dumps(d),"FINAL_LIVE_B"),d)
        with self.assertRaises(SystemExit):day_limits(json.dumps(dict(d,quantity=2)),"FINAL_LIVE_B")

    def opening(self):
        for symbol in reg.SYMBOLS:
            (self.old/f"restrictions-REAL-{symbol}.sha256").unlink()
        self.state["events"]={}
        self.now=int(dt.datetime.fromisoformat(self.day+"T10:00:00+09:00").timestamp()*1000)
        self.limits=dict(spacingMillis=1000,authCooldownMillis=60000,dailyCaps={op:30 for op in reg.KINDS})
        self.state["budgets"]=[[d,op,30,used,last] for d,used,last in
                               [("2026-10-15",3,self.now-86400000),(self.day,0,0)] for op in sorted(reg.KINDS)]
        self.facts=dict(schema="PRE_V10",sourceDb=self.source,historicalMaskFloor={"005930":0,"000660":2},
                        usageFloor=[row[:2]+row[3:] for row in self.state["budgets"][:5]])
        self.review=dict(operationId=str(uuid.uuid4()),source=self.facts,target=self.identity,day=self.day,
                         startedAt=self.now,validUntil=self.now+3600000,priorMarketState="UNKNOWN",
                         observationScope="synthetic short window",historyConclusion="NO_V10_DEPLOYMENT_OR_USE",
                         knownRestrictions={s:dict(mask=m,evidenceAt=self.now-100 if m else 0,reference="fixture observation")
                                            for s,m in self.facts["historicalMaskFloor"].items()},
                         accountReview=dict(day=self.day,providerKeyHash=self.identity["providerKeyHash"],
                                            exclusiveUseConfirmed=True,limitsAndRemainingConfirmed=True,
                                            issuanceCooldownConfirmed=True,externalUsageReconciled=True))
        self.review_usage()

    def review_usage(self):
        raw=json.dumps(dict(day=self.day,providerKeyHash=self.identity["providerKeyHash"],checkedAt=self.now,
                            sourceReference="synthetic account receipt",officialLimitReference="synthetic official schedule",
                            minimumSpacingMillis=1000,minimumAuthCooldownMillis=60000,budgets=self.state["budgets"])).encode()
        (self.root/"reviewed-provider-usage.json").write_bytes(raw)
        self.review["accountReview"]["evidenceSha256"]=hashlib.sha256(raw).hexdigest()
        self.seal(self.review)

    def register_opening(self,first=True,sql=None):
        reg.registration(self.old,self.new,self.identity,self.day,sql or self.target_query,object_id,first,
                         lambda _: self.fail("Cannot query V10 tables on a V9 predecessor"),
                         legacy_facts=lambda:self.facts,now_ms=self.now,session_end=self.now+1000,limits=self.limits)

    def test_opening_records_only_prospective_state(self):
        self.opening()
        sql=Mock(side_effect=self.target_query)
        self.register_opening(sql=sql)
        tx=next(call.args[0] for call in sql.call_args_list if call.args[0].startswith("START TRANSACTION"))
        self.assertIn("'000660',1,2,'BASELINE_",tx)
        self.assertIn("'005930',1,0,'BASELINE_",tx)
        self.assertIn("'2026-10-15','TOKEN',30,3",tx)
        self.register_opening(False)
        with self.assertRaises(ValueError):self.register_opening()
        with self.assertRaisesRegex(ValueError,"history lost"):
            self.register_opening(False,lambda q:"" if q.startswith("SELECT digest") else self.target_query(q))

    def test_v10_evidence_never_falls_back(self):
        self.opening()
        for marker in ("restrictions-REAL-005930.sha256.pending","final-budget.sha256"):
            path=self.old/marker
            path.touch()
            with self.assertRaisesRegex(ValueError,"V10 ledger"):self.register_opening()
            path.unlink()
        self.facts["schema"]="AMBIGUOUS"
        self.seal(self.review)
        with self.assertRaisesRegex(ValueError,"origin"):self.register_opening()
        self.assertFalse(any(self.new.iterdir()))

    def test_known_restriction_cannot_be_dropped(self):
        self.opening()
        self.review["knownRestrictions"]["000660"]["mask"]=0
        self.seal(self.review)
        with self.assertRaisesRegex(ValueError,"known restriction"):self.register_opening()

    def test_reconciled_account_file_and_local_floors_are_independent(self):
        self.opening()
        self.state["budgets"][0][3]=0
        self.seal(self.review)
        with self.assertRaisesRegex(ValueError,"Account-wide"):self.register_opening()
        self.review_usage()
        with self.assertRaisesRegex(ValueError,"erases"):self.register_opening()
        self.state["budgets"][0][3]=3
        self.state["budgets"][0][4]-=1
        self.review_usage()
        with self.assertRaisesRegex(ValueError,"cooldown"):self.register_opening()

    def test_review_binding_expiry_and_unknown(self):
        self.opening()
        for key,value in (("target",{}),("day","2026-10-15"),("priorMarketState","CLEAR"),
                          ("historyConclusion","UNKNOWN"),("validUntil",self.now)):
            with self.subTest(key=key):
                self.seal({**self.review,key:value})
                with self.assertRaises(ValueError):self.register_opening()
        self.review["accountReview"]["exclusiveUseConfirmed"]=False
        self.seal(self.review)
        with self.assertRaisesRegex(ValueError,"account review"):self.register_opening()
        self.assertFalse(any(self.new.iterdir()))

    def test_interrupted_opening_keeps_one_use_claim(self):
        self.opening()
        def fail(q):
            if q.startswith("START"):raise RuntimeError("interruption")
            return self.target_query(q)
        with self.assertRaises(RuntimeError):self.register_opening(sql=fail)
        self.assertTrue((self.old/"final-transfer.used").is_file())
        self.assertTrue((self.new/"final-registration.pending").is_file())
        with self.assertRaises(ValueError):self.register_opening()

    def test_weaker_runtime_limits_rejected(self):
        self.opening()
        self.limits["authCooldownMillis"]-=1
        with self.assertRaisesRegex(ValueError,"Account-wide"):self.register_opening()

    def test_cold_schema_must_be_positively_identified_and_frozen(self):
        stopped=dt.datetime.fromisoformat("2026-10-15T15:01:12+09:00")
        release=stopped+dt.timedelta(hours=2)
        tables="accounts holdings orders stocks users user_role_audit paper_accounts paper_fills paper_quote_sessions paper_schedule_checks stock_catalog stock_catalog_state paper_positions paper_watchlist".split()
        files=[str(int(stopped.timestamp())),"server-uuid="+self.source]+[t+".ibd" for t in tables]
        verify_legacy_schema(files,self.source,stopped,release)
        for altered in (files[:-1],files+["paper_restriction_events.ibd"],files+["paper_provider_budget.ibd"],
                        files+["flyway_schema_history.ibd"],files+[str(int(stopped.timestamp())+1)]):
            with self.subTest(files=altered),self.assertRaises(SystemExit):
                verify_legacy_schema(altered,self.source,stopped,release)
        with self.assertRaises(SystemExit):verify_legacy_schema(files,self.source,release,release)

if __name__=="__main__":unittest.main()

"""Check the durable startup fence before publishing any synthetic all-clear."""
import json
import paper_smoke as smoke
from paper_ci import out, record

def main():
    smoke.policy = 'QUOTE_SIMULATION'
    prior = json.loads((out/'quote-restart.private.json').read_text())
    status, token = smoke.api('POST','auth/login',prior['login'])
    assert status == 200
    account = prior['id']
    checks = {}
    def check(key,condition):
        record('quote-restart.json',checks,key,condition)
    smoke.set_market(token,'VI_UNCONFIRMED',expect='RESTART_UNVERIFIED')
    check('previous-veto-not-lost',smoke.send(token,account,'blocked-restart')[0]==422)
    check('persistent-idempotency',smoke.send(token,account,'lost')[1]==prior['fill'])
    check('cash-shares-cost-realized-fills-preserved',smoke.state(account)==prior['state'])
    smoke.set_market(token)
    check('explicit-safe-market-restores-synthetic-orders',smoke.send(token,account,'after-clear')[0]==200)
    print(len(checks),'checks PASS')

if __name__=='__main__':
    main()

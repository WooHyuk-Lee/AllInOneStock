import assert from "node:assert/strict";
import { fredTargetRange, safeInsightLink, insightNumber, trendGeometry, statusLabels, reasonLabel } from "../src/utils/insights.ts";
let passed=0;const check=(name,fn)=>{fn();passed++;console.log("PASS "+name);};
for(const link of ["javascript:alert(1)","data:text/html,evil","http://127.0.0.1/","https://me:secret@example.com/","https://x.local/","http://[::1]/"]){check("unsafe link "+link.split(":")[0],()=>assert.equal(safeInsightLink(link),null));}
check("public source",()=>assert.equal(safeInsightLink("https://www.bls.gov/"),"https://www.bls.gov/"));
check("missing not zero",()=>assert.equal(insightNumber(null),"—"));check("true zero",()=>assert.equal(insightNumber(0),"0"));check("nonfinite",()=>assert.equal(insightNumber(Infinity),"—"));
check("trend sorted and missing month disconnected",()=>{const g=trendGeometry([{period:"2026-10",value:4,preliminary:false},{period:"2026-08",value:2,preliminary:false}]);assert.equal(g.coords[0].period,"2026-08");assert.equal((g.path.match(/M/g)||[]).length,2);});
check("flat line finite",()=>assert.ok(!trendGeometry([{period:"2026-10",value:0,preliminary:false}]).path.includes("NaN")));
check("stale wording",()=>assert.equal(statusLabels.STALE,"최신 확인 지연"));check("rate limit wording",()=>assert.ok(reasonLabel("RATE_LIMITED").includes("한도")));
const lower={indicatorId:"us-rate-lower",provider:"FRED",unit:"%",status:"OK",period:"2026-11-23",fetchedAt:"2026-11-24T00:00:00Z",value:3};
const upper={...lower,indicatorId:"us-rate-upper",value:3.25};
check("matched target range",()=>assert.equal(fredTargetRange([lower,upper]).upper,3.25));
for(const [name,change] of Object.entries({date:{period:"2026-11-22"},snapshot:{fetchedAt:"2026-11-23T00:00:00Z"},unit:{unit:"USD"},provider:{provider:"BLS"},inverted:{value:2},missing:{value:null},nonfinite:{value:Infinity},unavailable:{status:"UNAVAILABLE"}}))check("range rejects "+name,()=>assert.equal(fredTargetRange([lower,{...upper,...change}]),null));
check("stale range stays explicit",()=>assert.equal(fredTargetRange([{...lower,status:"STALE"},upper]).stale,true));
check("negative ordered rate not silently altered",()=>assert.equal(fredTargetRange([{...lower,value:-1},{...upper,value:0}]).lower,-1));
check("missing upper not fabricated",()=>assert.equal(fredTargetRange([lower]),null));
const truck={indicatorId:"us-trucking",provider:"FRED",seriesId:"TRUCKD11",frequency:"MONTHLY",unit:"지수 (2015=100)",value:104.3};
check("monthly FRED truck series is not a policy rate",()=>assert.equal(fredTargetRange([truck]),null));
check("truck index cannot alter the paired daily rates",()=>assert.equal(fredTargetRange([truck,lower,upper]).lower,3));
check("truck trend leaves missing months open",()=>{
  const g=trendGeometry([{period:"2026-08",value:102},{period:"2026-09",value:103},{period:"2026-11",value:104.3}]);
  assert.equal(g.coords.length,3);assert.equal((g.path.match(/M/g)||[]).length,2);
});
console.log(JSON.stringify({passed,failed:0}));

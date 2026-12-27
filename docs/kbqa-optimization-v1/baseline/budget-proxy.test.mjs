import test from 'node:test';
import assert from 'node:assert/strict';
import {Budget} from './budget-proxy.mjs';
const request=()=>({model:'deepseek-v4-pro',messages:[{role:'user',content:'synthetic budget test'}],max_tokens:4096});
test('rejects request whose worst case exceeds remaining budget',()=>{
  const b=new Budget(1);assert.throws(()=>b.reserve(request()),/BUDGET_EXHAUSTED/);assert.equal(b.busy,false);
});
test('reserves before dispatch and disallows concurrent fallback',()=>{
  const b=new Budget();const r=b.reserve(request());assert.ok(b.pending>0);assert.throws(()=>b.reserve(request()),/SERIAL_ONLY/);
  b.settle(r,{prompt_tokens:10,completion_tokens:20});assert.equal(b.accounted,10*9+20*27);assert.equal(b.pending,0);
});
test('missing usage charges reservation and halts further calls',()=>{
  const b=new Budget();const r=b.reserve(request());b.unknown(r);assert.equal(b.accounted,r.reserve);assert.throws(()=>b.reserve(request()),/ACCOUNTING_HALTED/);
});
test('usage exceeding bounds halts instead of treating cost as zero',()=>{
  const b=new Budget();const r=b.reserve(request());b.settle(r,{prompt_tokens:1,completion_tokens:5000});assert.equal(b.halted,true);assert.equal(b.accounted,r.reserve);
});
test('rejects unknown providers, unbounded outputs, streams and tools',()=>{
  for(const change of [{model:'other'},{max_tokens:null},{max_tokens:4097},{stream:true},{tools:[]}]) assert.throws(()=>new Budget().reserve({...request(),...change}));
});
test('resuming preserves all prior unknown reservations and cannot regain quota',()=>{
  const b=new Budget(9_000_000,1_560_099);assert.equal(b.accounted,1_560_099);
  const r=b.reserve(request());b.unknown(r);assert.equal(b.accounted,1_560_099+r.reserve);assert.equal(b.halted,true);
  assert.throws(()=>new Budget(9_000_000,-1),/INVALID_OPENING/);assert.throws(()=>new Budget(9_000_000,9_000_000),/INVALID_OPENING/);
});

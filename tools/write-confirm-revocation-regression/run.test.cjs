const { test } = require('node:test');
const assert = require('node:assert/strict');
const { assessOutcome } = require('./run.cjs');

const base = { name: '同实例', businessCount: 0, artifactCount: 0, credentials: ['pending'], missingTool: false,
  calls: [{ tool: 'call_interface', status: 'denied' }], decisions: ['DENY:ENDPOINT_NOT_FOUND_OR_FORBIDDEN'] };

test('同实例需观察到网关拒绝', () => {
  assert.equal(assessOutcome(base), '网关权限检查');
  assert.throws(() => assessOutcome({ ...base, decisions: [] }), /不能判定通过/);
});

test('跨实例可验证框架工具缺失，但同实例不可冒充网关拒绝', () => {
  const stopped = { ...base, calls: [{ tool: 'call_interface', status: 'error' }], decisions: [], missingTool: true };
  assert.equal(assessOutcome({ ...stopped, name: '跨实例' }), '框架工具层');
  assert.throws(() => assessOutcome(stopped), /同实例未观察到网关拒绝/);
});

test('业务已执行、工件已产生或凭据被消费时不得通过', () => {
  assert.throws(() => assessOutcome({ ...base, businessCount: 1 }), /业务访问/);
  assert.throws(() => assessOutcome({ ...base, artifactCount: 1 }), /测试工件/);
  assert.throws(() => assessOutcome({ ...base, credentials: ['approved'] }), /凭据状态/);
});

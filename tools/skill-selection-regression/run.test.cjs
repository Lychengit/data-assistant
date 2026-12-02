const { test } = require('node:test');
const assert = require('node:assert/strict');
const { validate } = require('./run.cjs');

const expected = { skill: 'skill-a', endpoint: 'api-a' };
const skill = { phase: 'result', name: 'skill_details', status: 'success', args: { skillCode: 'skill-a' } };
const detail = { phase: 'result', name: 'interface_details', status: 'success', args: { endpointCode: 'api-a' } };
const call = { phase: 'result', name: 'call_interface', status: 'success', args: { endpointCode: 'api-a' } };
const start = name => ({ phase: 'start', name });

test('串行读取并调用通过；skillCode 可省略', () => {
  const timeline = [start('skill_details'), skill, start('interface_details'), detail, start('call_interface'), call];
  assert.deepEqual(validate({ calls: [skill, detail, call], timeline, answer: '' }, expected), []);
});

test('技能与接口详情并行时，即使结果按顺序返回也不得判为串行', () => {
  const timeline = [start('skill_details'), start('interface_details'), skill, detail, start('call_interface'), call];
  assert.ok(validate({ calls: [skill, detail, call], timeline, answer: '' }, expected).includes('未等技能详情返回就开始读取接口详情'));
});

test('接口结果返回之前开始调用必须报错', () => {
  const timeline = [start('skill_details'), skill, start('interface_details'), start('call_interface'), detail, call];
  assert.ok(validate({ calls: [skill, detail, call], timeline, answer: '' }, expected).includes('未等接口详情返回就开始调用接口'));
});

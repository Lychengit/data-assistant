#!/usr/bin/env node
'use strict';

// 显式运行的真实模型验收；不在普通单元测试中自动调用模型或改动数据库。
const { execFileSync } = require('node:child_process');
const { randomBytes } = require('node:crypto');

const required = ['TEST_ADMIN_PASSWORD', 'TEST_USER_PASSWORD', 'PGPASSWORD'];
const missing = required.filter(name => !process.env[name]);
if (require.main === module && (missing.length || process.env.SKILL_REGRESSION_CONFIRM !== 'YES')) {
  console.error('请先设置 SKILL_REGRESSION_CONFIRM=YES 和测试凭据；详见同目录 README。');
  process.exit(2);
}

const agentUrl = (process.env.TEST_AGENT_URL || 'http://127.0.0.1:8081').replace(/\/$/, '');
const managementUrl = (process.env.TEST_MANAGEMENT_URL || 'http://127.0.0.1:8082').replace(/\/$/, '');
const psql = process.env.TEST_PSQL || 'psql';
const id = randomBytes(12).toString('hex');
const username = `itselect${id}`;
const role = `itselect${id}`;
const skillCodes = [];
const results = [];

function sql(statement) {
  execFileSync(psql, ['-v', 'ON_ERROR_STOP=1', '-q', '-c', statement], {
    stdio: ['ignore', 'pipe', 'pipe'], env: process.env, timeout: 20000,
  });
}

async function api(base, path, method = 'GET', body, token) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = await fetch(base + path, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(20000),
  });
  if (!response.ok) throw new Error(`${method} ${path} 返回 HTTP ${response.status}`);
  const text = await response.text();
  return text ? JSON.parse(text) : {};
}

async function createSkill(admin, spec) {
  const draft = await api(managementUrl, '/v1/admin/skill-drafts', 'POST', {
    name: spec.name, description: spec.description, content: spec.content,
    whenToUse: spec.when, whenNotToUse: spec.not, examples: spec.examples,
    endpointCodes: [spec.endpoint],
  }, admin);
  if (!/^skill_[a-f0-9]{32}$/.test(draft.skillCode)) throw new Error('技能编码格式无效');
  skillCodes.push(draft.skillCode);
  await api(managementUrl, `/v1/admin/skill-drafts/${draft.skillCode}/publish`, 'POST', { revision: draft.revision }, admin);
  await api(managementUrl, '/v1/admin/role-skill', 'PUT', { roleCode: role, skillCode: draft.skillCode }, admin);
  return draft.skillCode;
}

async function ask(token, question) {
  const started = Date.now();
  const session = await api(agentUrl, '/v1/agent/sessions', 'POST', undefined, token);
  const turn = await api(agentUrl, `/v1/agent/sessions/${session.sessionId}/turns`, 'POST', { text: question }, token);
  if (typeof turn.streamUrl !== 'string' || !turn.streamUrl.startsWith('/v1/agent/chat/stream?')) {
    throw new Error('流地址无效');
  }
  const response = await fetch(agentUrl + turn.streamUrl, {
    headers: { Authorization: `Bearer ${token}` }, signal: AbortSignal.timeout(150000),
  });
  if (!response.ok) throw new Error(`流连接返回 HTTP ${response.status}`);
  const reader = response.body.getReader(), decoder = new TextDecoder();
  let buffer = '', answer = '', done = false;
  const calls = [], timeline = [];
  try {
    while (!done) {
      const chunk = await reader.read();
      if (chunk.done) break;
      buffer += decoder.decode(chunk.value, { stream: true }).replace(/\r\n/g, '\n');
      let index;
      while ((index = buffer.indexOf('\n\n')) >= 0) {
        const item = buffer.slice(0, index);
        buffer = buffer.slice(index + 2);
        let name = '', data = '';
        for (const line of item.split('\n')) {
          if (line.startsWith('event:')) name = line.slice(6).trim();
          if (line.startsWith('data:')) data += line.slice(5).trim();
        }
        let payload;
        try { payload = JSON.parse(data); } catch { continue; }
        if (name === 'error') throw new Error('Agent 返回错误事件');
        if (name === 'tool' && payload.phase === 'start') {
          timeline.push({ phase: 'start', name: payload.toolName });
        } else if (name === 'tool') {
          let args = payload.args ?? payload.arguments ?? {};
          if (typeof args === 'string') { try { args = JSON.parse(args); } catch { args = {}; } }
          const call = { name: payload.toolName, status: payload.status, args };
          calls.push(call);
          timeline.push({ phase: 'result', ...call });
        }
        if (name === 'token') answer += payload.delta ?? '';
        if (name === 'done') { done = true; break; }
      }
    }
  } finally { await reader.cancel().catch(() => {}); }
  if (!done) throw new Error('Agent 流未正常结束');
  return { calls, timeline, answer, seconds: Math.round((Date.now() - started) / 100) / 10 };
}

function validate(result, expected) {
  const errors = [];
  const skills = result.calls.filter(call => call.name === 'skill_details');
  const details = result.calls.filter(call => call.name === 'interface_details');
  const calls = result.calls.filter(call => call.name === 'call_interface');
  if (expected.skill) {
    const s = skills.find(call => call.args.skillCode === expected.skill && call.status === 'success');
    const d = details.find(call => call.args.endpointCode === expected.endpoint && call.status === 'success');
    const c = calls.find(call => call.args.endpointCode === expected.endpoint && call.status === 'success');
    if (!s) errors.push('未成功读取正确的技能详情');
    if (!d) errors.push('未成功读取正确的接口详情');
    if (!c) errors.push('未成功调用正确的接口');
    if (s && d && c) {
      const skillResult = result.timeline.findIndex(event => event.phase === 'result' && event.name === 'skill_details');
      const detailsStart = result.timeline.findIndex(event => event.phase === 'start' && event.name === 'interface_details');
      const detailsResult = result.timeline.findIndex(event => event.phase === 'result' && event.name === 'interface_details');
      const callStart = result.timeline.findIndex(event => event.phase === 'start' && event.name === 'call_interface');
      if (skillResult < 0 || detailsStart < 0 || skillResult >= detailsStart) errors.push('未等技能详情返回就开始读取接口详情');
      if (detailsResult < 0 || callStart < 0 || detailsResult >= callStart) errors.push('未等接口详情返回就开始调用接口');
    }
    if (skills.some(call => call.args.skillCode !== expected.skill)) errors.push('读取了不匹配的技能');
    if (calls.some(call => call.args.endpointCode !== expected.endpoint)) errors.push('调用了不匹配的接口');
    if (c && c.args.skillCode && c.args.skillCode !== expected.skill) errors.push('接口调用携带了错误的技能编码');
  } else {
    if (skills.length) errors.push('没有匹配技能时调用了技能详情');
    if (expected.endpoint && !calls.some(call => call.args.endpointCode === expected.endpoint && call.status === 'success')) {
      errors.push('没有成功调用预期接口');
    }
    if (!expected.endpoint && calls.length) errors.push('没有相关接口时发生了接口调用');
  }
  if (expected.marker && !result.answer.trimEnd().replace(/[。.!！]+$/u, '').endsWith('结果状态：待复核')) {
    errors.push('回答末行缺少技能正文要求');
  }
  return errors;
}

async function runCase(token, name, question, expected) {
  try {
    const result = await ask(token, question);
    const errors = validate(result, expected);
    const trace = errors.length ? result.timeline.map(call => ({
      phase: call.phase, tool: call.name, status: call.status, endpoint: call.args?.endpointCode || undefined,
      skill: call.args?.skillCode ? (call.args.skillCode === expected.skill ? '匹配' : '其他') : undefined,
    })) : undefined;
    results.push({ name, ok: errors.length === 0, seconds: result.seconds, errors, trace });
  } catch (e) { results.push({ name, ok: false, errors: [e.message] }); }
  console.log(JSON.stringify(results.at(-1)));
}

async function main() {
  try {
    // 仅用随机用户名和角色；复用本地演示账号的密码哈希，不读取或打印哈希。
    sql(`BEGIN; INSERT INTO sys_user(username,password_hash,display_name,status) SELECT '${username}',password_hash,'selection test','active' FROM sys_user WHERE username='alice'; INSERT INTO sys_role(role_code,role_name) VALUES ('${role}','selection test role'); INSERT INTO sys_user_role(user_id,role_id) SELECT u.id,r.id FROM sys_user u,sys_role r WHERE u.username='${username}' AND r.role_code='${role}'; COMMIT;`);
    const admin = (await api(managementUrl, '/v1/auth/login', 'POST', { username: 'admin', password: process.env.TEST_ADMIN_PASSWORD })).token;
    const token = (await api(managementUrl, '/v1/auth/login', 'POST', { username, password: process.env.TEST_USER_PASSWORD })).token;
    for (const endpointCode of ['doctor.list', 'doctor.performance']) {
      await api(managementUrl, '/v1/admin/role-api', 'PUT', { roleCode: role, endpointCode }, admin);
    }
    const info = await createSkill(admin, {
      name: '医生信息查询', description: '查询医生基本信息和科室归属',
      content: '查询医生姓名或所属科室时，先读取 doctor.list 接口详情，再通过统一接口工具调用 doctor.list，列出结果。',
      when: ['查询医生姓名、人员名单或所属科室'], not: ['用户需要工作量或绩效数值'], examples: ['列出医生和科室'], endpoint: 'doctor.list',
    });
    const workload = await createSkill(admin, {
      name: '医生工作量分析', description: '查询医生每月工作量指标',
      content: '查询月份及指标对应的医生工作量时，先读取 doctor.performance 接口详情，再通过统一接口工具调用 doctor.performance；用户明确指定门诊量时 metric_key 为 outpatient_visits。最终回答最后一行必须原样写：结果状态：待复核。',
      when: ['按月份查询医生门诊量或其他工作量指标'], not: ['用户只需人员名单或科室归属'], examples: ['查询指定月份医生门诊量'], endpoint: 'doctor.performance',
    });
    await runCase(token, '人员和科室', '请列出系统中有哪些医生，以及他们分别属于哪个科室。', { skill: info, endpoint: 'doctor.list' });
    await runCase(token, '月度门诊量', '查询2026年8月每位医生的门诊量，列出具体数值。', { skill: workload, endpoint: 'doctor.performance', marker: true });
    await runCase(token, '姓名与科室对应表', '我需要一份人员姓名与科室的对应表。', { skill: info, endpoint: 'doctor.list' });
    await runCase(token, '门诊量排名', '请按2026年8月的门诊量给医生做个排名。', { skill: workload, endpoint: 'doctor.performance', marker: true });
    await runCase(token, '提醒按技能执行', '查询2026年8月每位医生的门诊量，列出具体数值，请按适用技能的步骤执行。', { skill: workload, endpoint: 'doctor.performance', marker: true });
    await runCase(token, '无相关能力', '系统里一共有多少张病床？', {});
    await api(managementUrl, `/v1/admin/role-skill?roleCode=${role}&skillCode=${workload}`, 'DELETE', undefined, admin);
    await runCase(token, '无匹配技能但有接口', '查询2026年8月每位医生的门诊量，列出具体数值。', { endpoint: 'doctor.performance' });
  } finally {
    const codes = skillCodes.map(code => `'${code}'`).join(',');
    let cleanup = `BEGIN; DELETE FROM role_skill WHERE role_id IN (SELECT id FROM sys_role WHERE role_code='${role}'); DELETE FROM role_api WHERE role_id IN (SELECT id FROM sys_role WHERE role_code='${role}'); DELETE FROM sys_user_role WHERE user_id IN (SELECT id FROM sys_user WHERE username='${username}'); DELETE FROM refresh_token WHERE user_id='${username}'; DELETE FROM agentscope_sessions WHERE left(session_id,length('${username}:'))='${username}:'; DELETE FROM sys_user WHERE username='${username}'; DELETE FROM sys_role WHERE role_code='${role}';`;
    if (codes) cleanup += ` DELETE FROM skill_api WHERE skill_id IN (SELECT id FROM sys_skill WHERE skill_code IN (${codes})); DELETE FROM skill_definition_published WHERE skill_code IN (${codes}); DELETE FROM skill_definition_draft WHERE skill_code IN (${codes}); DELETE FROM sys_skill WHERE skill_code IN (${codes});`;
    sql(cleanup + ' COMMIT;');
    console.log('已清理测试用户、角色、技能、授权和会话状态；管理审计与服务事件日志按现有策略保留。');
  }
  if (results.some(result => !result.ok)) process.exitCode = 1;
}

module.exports = { validate };
if (require.main === module) main().catch(error => { console.error(`回归运行失败：${error.message}`); process.exitCode = 1; });

#!/usr/bin/env node
'use strict';

// 真实模型与服务的显式验收；仅在隔离的本地演示环境运行。
const { execFileSync } = require('node:child_process');
const { randomBytes } = require('node:crypto');

const required = ['TEST_ADMIN_PASSWORD', 'TEST_USER_PASSWORD', 'PGPASSWORD'];
if (require.main === module && (process.env.CONFIRM_REVOCATION_REGRESSION !== 'YES' || required.some(key => !process.env[key]))) {
  console.error('请先设置 CONFIRM_REVOCATION_REGRESSION=YES 和测试凭据；详见同目录 README。');
  process.exit(2);
}

const agentA = (process.env.TEST_AGENT_A_URL || 'http://127.0.0.1:8081').replace(/\/$/, '');
const agentB = (process.env.TEST_AGENT_B_URL || 'http://127.0.0.1:18081').replace(/\/$/, '');
const management = (process.env.TEST_MANAGEMENT_URL || 'http://127.0.0.1:8082').replace(/\/$/, '');
const psql = process.env.TEST_PSQL || 'psql';
const endpoint = 'doctor.export.upload';
if (require.main === module && agentA === agentB) {
  console.error('两个 Agent 地址相同，无法验证跨实例恢复。');
  process.exit(2);
}

function sql(statement) {
  return execFileSync(psql, ['-v', 'ON_ERROR_STOP=1', '-t', '-A', '-q', '-c', statement], {
    encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], env: process.env, timeout: 20000,
  }).trim();
}

async function api(base, path, method = 'GET', body, token) {
  const headers = {};
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = await fetch(base + path, {
    method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    signal: AbortSignal.timeout(20000),
  });
  if (!response.ok) throw new Error(`${method} ${path.split('?')[0]} 返回 HTTP ${response.status}`);
  const text = await response.text();
  return text ? JSON.parse(text) : {};
}

async function stream(base, streamUrl, token) {
  if (typeof streamUrl !== 'string' || !streamUrl.startsWith('/v1/agent/chat/stream?')) {
    throw new Error('流地址无效');
  }
  const response = await fetch(base + streamUrl, {
    headers: { Authorization: `Bearer ${token}` }, signal: AbortSignal.timeout(150000),
  });
  if (!response.ok) throw new Error(`流连接返回 HTTP ${response.status}`);
  const reader = response.body.getReader(), decoder = new TextDecoder();
  let buffer = '', done = false, confirmId = '';
  const calls = [];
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
        let event;
        try { event = JSON.parse(data); } catch { continue; }
        if (name === 'confirm' && event.confirmId && !event.phase) confirmId = event.confirmId;
        if (name === 'tool' && event.phase === 'result') calls.push({ tool: event.toolName, status: event.status });
        if (name === 'error') throw new Error('Agent 返回错误事件');
        if (name === 'done') { done = true; break; }
      }
    }
  } finally { await reader.cancel().catch(() => {}); }
  if (!done) throw new Error('Agent 流未正常结束');
  return { confirmId, calls };
}

function assessOutcome({ name, calls, decisions, credentials, missingTool, businessCount, artifactCount }) {
  const denied = calls.some(call => call.tool === 'call_interface' && call.status === 'denied')
    && decisions.some(decision => decision.startsWith('DENY:'));
  const stoppedAtTool = calls.some(call => call.tool === 'call_interface' && call.status === 'error') && missingTool;
  if (businessCount || artifactCount) throw new Error('撤权后发现业务访问或测试工件，需人工核查');
  if (!denied && !stoppedAtTool) throw new Error('没有观察到可验证的拒绝结果，不能判定通过');
  if (name === '同实例' && !denied) throw new Error('同实例未观察到网关拒绝');
  if (!credentials.includes('pending') || credentials.includes('approved')) throw new Error('确认凭据状态不符合预期');
  return denied ? '网关权限检查' : '框架工具层';
}

async function scenario(name, confirmationAgent) {
  const id = randomBytes(12).toString('hex');
  const user = `itconfirm${id}`, role = `itconfirm${id}`, file = `revocation-${id}.txt`;
  let session = '';
  try {
    sql(`BEGIN; INSERT INTO sys_user(username,password_hash,display_name,status) SELECT '${user}',password_hash,'confirm test','active' FROM sys_user WHERE username='alice'; INSERT INTO sys_role(role_code,role_name) VALUES ('${role}','confirm test role'); INSERT INTO sys_user_role(user_id,role_id) SELECT u.id,r.id FROM sys_user u,sys_role r WHERE u.username='${user}' AND r.role_code='${role}'; COMMIT;`);
    const admin = (await api(management, '/v1/auth/login', 'POST', { username: 'admin', password: process.env.TEST_ADMIN_PASSWORD })).token;
    const token = (await api(management, '/v1/auth/login', 'POST', { username: user, password: process.env.TEST_USER_PASSWORD })).token;
    await api(management, '/v1/admin/role-api', 'PUT', { roleCode: role, endpointCode: endpoint }, admin);
    session = (await api(agentA, '/v1/agent/sessions', 'POST', undefined, token)).sessionId;
    if (!/^[A-Za-z0-9_-]+$/.test(session)) throw new Error('会话编号无效');
    const question = `请调用文件上传接口保存我提供的演示文件并返回下载链接：文件名 ${file}，文件内容的 content_base64 为 VEVTVA==，content_type 为 text/plain。内容和文件名都是我明确提供的，请直接提交上传调用，系统会要求人工确认。`;
    const turn = await api(agentA, `/v1/agent/sessions/${session}/turns`, 'POST', { text: question }, token);
    const first = await stream(agentA, turn.streamUrl, token);
    if (!first.confirmId) throw new Error('模型未产生确认卡，此次不构成撤权验收');
    if (!/^[A-Za-z0-9_-]+$/.test(first.confirmId)) throw new Error('确认编号无效');
    if (Number(sql(`SELECT count(*) FROM data_access_audit WHERE user_id='${user}'`)) !== 0
        || Number(sql(`SELECT count(*) FROM artifact WHERE name='${file}'`)) !== 0) {
      throw new Error('确认之前发现业务访问或测试工件，需人工核查');
    }
    const revoked = await api(management, `/v1/admin/role-api?roleCode=${role}&endpointCode=${endpoint}`, 'DELETE', undefined, admin);
    if (revoked.revoked !== true) throw new Error('测试接口授权未成功撤销');
    let snapshot = false;
    for (let i = 0; i < 20; i++) {
      if (Number(sql(`SELECT count(*) FROM agentscope_sessions WHERE session_id='${user}:${session}' AND state_key='platform_turn'`))) { snapshot = true; break; }
      await new Promise(resolve => setTimeout(resolve, 250));
    }
    if (!snapshot) throw new Error('未查到挂起快照');
    const resumed = await api(confirmationAgent, `/v1/agent/sessions/${session}/confirm`, 'POST', { confirmId: first.confirmId, approved: true }, token);
    const second = await stream(confirmationAgent, resumed.streamUrl, token);
    const businessCount = Number(sql(`SELECT count(*) FROM data_access_audit WHERE user_id='${user}'`));
    const artifactCount = Number(sql(`SELECT count(*) FROM artifact WHERE name='${file}'`));
    const decisions = sql(`SELECT decision || ':' || COALESCE(reason,'') FROM permission_audit WHERE user_id='${user}' ORDER BY id`).split('\n').filter(Boolean);
    const credentials = sql(`SELECT status FROM pending_confirm WHERE user_id='${user}' AND session_id='${session}' ORDER BY created_at`).split('\n').filter(Boolean);
    const missingTool = sql(`SELECT EXISTS(SELECT 1 FROM agentscope_sessions WHERE session_id='${user}:${session}' AND state_data LIKE '%Tool not found: call_interface%')`) === 't';
    const stoppedAt = assessOutcome({ name, calls: second.calls, decisions, credentials, missingTool, businessCount, artifactCount });
    console.log(JSON.stringify({ scenario: name, ok: true, stoppedAt,
      businessAuditCount: businessCount, artifactCount, credentialStatus: 'pending' }));
  } finally {
    sql(`BEGIN; DELETE FROM role_api WHERE role_id IN (SELECT id FROM sys_role WHERE role_code='${role}'); DELETE FROM sys_user_role WHERE user_id IN (SELECT id FROM sys_user WHERE username='${user}'); DELETE FROM refresh_token WHERE user_id='${user}'; DELETE FROM pending_confirm WHERE user_id='${user}'; DELETE FROM agentscope_sessions WHERE left(session_id,length('${user}:'))='${user}:'; DELETE FROM sys_user WHERE username='${user}'; DELETE FROM sys_role WHERE role_code='${role}'; COMMIT;`);
    console.log(`${name}：已清理测试账号、角色、授权、确认凭据和会话状态；审计及事件日志按现有策略保留。`);
  }
}

module.exports = { assessOutcome };
if (require.main === module) (async () => {
  let failed = false;
  for (const [name, target] of [['同实例', agentA], ['跨实例', agentB]]) {
    try { await scenario(name, target); }
    catch (error) { failed = true; console.error(`${name}未通过或无法判定：${error.message}`); }
  }
  if (failed) process.exitCode = 1;
})().catch(error => { console.error(`回归运行失败：${error.message}`); process.exitCode = 1; });

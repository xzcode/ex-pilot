import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { applyPatch, parsePatch, reversePatch } from 'diff';
import guard, { wholeDiff } from '../../main/resources/io/execvori/runtime/external/opencode-guard.mjs';

async function fixture(action) {
  const temporary = fs.realpathSync(fs.mkdtempSync(path.join(os.tmpdir(), 'execvori-guard-test-')));
  const root = fs.mkdirSync(path.join(temporary, 'workspace')) ?? path.join(temporary, 'workspace');
  const ticket = path.join(temporary, 'authorized.json'), proof = path.join(temporary, 'ready.json');
  fs.writeFileSync(ticket, JSON.stringify({ nonce: 'test-nonce', sessionId: 'authorized-session' }));
  const hooks = {}, tools = new Map(), requests = [];
  const agents = [{ id: 'build', request: { settings: {}, headers: {}, body: {} }, permissions: [] }];
  const plugins = [{ id: 'opencode.config.policy', source: { type: 'builtin' }, state: { status: 'active' } },
    { id: guard.id, source: { type: 'local' }, state: { status: 'active' } }];
  const registration = { dispose: async () => {} };
  let effect = 'allow', decision = async () => {};
  const context = { sessionID: 'authorized-session', agent: 'build', messageID: 'message', id: 'tool-call', signal: new AbortController().signal };
  await guard.setup({ options: { root, ticket, proof, nonce: 'test-nonce' }, location: { directory: root },
    plugin: { list: async () => ({ data: plugins }) },
    agent: { transform: async callback => { callback({ list: () => agents }); return registration; }, list: async () => ({ data: agents }) },
    tool: { transform: async callback => { callback({ list: () => [...tools.values()], remove: id => tools.delete(id), add: tool => tools.set(tool.name, tool) }); return registration; },
      hook: async (name, callback) => { hooks['tool.' + name] = callback; return registration; } },
    permission: { hook: async (name, callback) => { hooks['permission.' + name] = callback; return registration; },
      assert: async request => { const event = { ...request, effect }; await hooks['permission.evaluate'](event); requests.push(event); if (event.effect === 'deny') throw Error('configured deny'); await decision(event); } },
    session: { hook: async (name, callback) => { hooks['session.' + name] = callback; return registration; } } });
  const call = (name, input) => tools.get(name).execute(input, context);
  try { await action({ root, temporary, ticket, proof, hooks, tools, requests, plugins, agents, context, call,
    setEffect: value => { effect = value; }, setDecision: value => { decision = value; } }); }
  finally { fs.rmSync(temporary, { recursive: true, force: true }); }
}

test('guard-owned tools preserve exact file text, force one-time edit review, and do not run builtin formatters', async () => fixture(async f => {
  assert.deepEqual([...f.tools.keys()].sort(), ['edit', 'grep', 'read', 'write']);
  fs.writeFileSync(path.join(f.root, 'data.txt'), 'first\nlast');
  assert.equal((await f.call('read', { path: 'data.txt' })).output, 'first\nlast');
  await f.call('edit', { path: 'data.txt', oldString: 'last', newString: 'changed' });
  assert.equal(fs.readFileSync(path.join(f.root, 'data.txt'), 'utf8'), 'first\nchanged');
  const edit = f.requests.find(request => request.action === 'edit');
  assert.equal(edit.effect, 'ask'); assert.deepEqual(edit.save, []);
  assert.equal(edit.metadata.files[0].status, 'modified');
  assert.match(edit.metadata.files[0].patch, /\\ No newline at end of file/);
  assert.equal((await f.call('grep', { path: 'data.txt', pattern: 'CHANGED', caseSensitive: false })).output, '2: changed');
  await f.call('write', { path: 'sub/new.txt', content: 'created\n' });
  assert.equal(fs.readFileSync(path.join(f.root, 'sub/new.txt'), 'utf8'), 'created\n');
}));

test('protected paths, directories, provider path expansion and symlinks are refused before permissions', async () => fixture(async f => {
  fs.writeFileSync(path.join(f.root, '.env'), 'SECRET');
  fs.writeFileSync(path.join(f.temporary, 'outside.txt'), 'PRIVATE');
  for (const value of ['.', '..', '.env', '.git/config', 'local:/outside.txt', '~/outside.txt', '$HOME/file', '../outside.txt', 'new\nname']) {
    await assert.rejects(f.call('read', { path: value }));
  }
  try { fs.symlinkSync(path.join(f.temporary, 'outside.txt'), path.join(f.root, 'linked.txt')); }
  catch (error) { if (!['EPERM', 'EACCES'].includes(error.code)) throw error; }
  if (fs.existsSync(path.join(f.root, 'linked.txt'))) await assert.rejects(f.call('read', { path: 'linked.txt' }));
  assert.equal(f.requests.length, 0);
}));

test('mandatory deny is retained and changed approval snapshots never write', async () => fixture(async f => {
  const file = path.join(f.root, 'source.txt'); fs.writeFileSync(file, 'before');
  f.setEffect('deny');
  await assert.rejects(f.call('write', { path: 'source.txt', content: 'after' }), /configured deny/);
  assert.equal(f.requests[0].effect, 'deny'); assert.equal(fs.readFileSync(file, 'utf8'), 'before');
  f.setEffect('allow'); f.setDecision(async event => { if (event.action === 'edit') fs.writeFileSync(file, 'external-change'); });
  await assert.rejects(f.call('write', { path: 'source.txt', content: 'after' }), /changed while approval/);
  assert.equal(fs.readFileSync(file, 'utf8'), 'external-change');
}));

test('every model path validates plugin, session, agent and exact instruction provenance', async () => fixture(async f => {
  const file = path.join(f.root, 'AGENTS.md'); fs.writeFileSync(file, 'Use tests.\n');
  const text = `Instructions from: ${file}\nUse tests.\n`;
  const event = { sessionID: 'authorized-session', system: [{ text, metadata: { experimental: { instructions: [{ key: 'core/instructions', text }] } } }], messages: [] };
  for (const name of ['context', 'compaction', 'generate', 'title']) await f.hooks['session.' + name](event);
  await assert.rejects(f.hooks['session.context']({ ...event, sessionID: 'unapproved-session' }), /unapproved provider session/);
  fs.writeFileSync(file, 'changed\n');
  await assert.rejects(f.hooks['session.context'](event), /changed or is outside/);
  fs.writeFileSync(file, 'Use tests.\n');
  f.plugins.push({ id: 'host-extension', source: { type: 'package' }, state: { status: 'active' } });
  await assert.rejects(f.hooks['session.context'](event), /unsupported provider plugin/); f.plugins.pop();
  f.agents[0].system = 'Unscoped config expansion';
  await assert.rejects(f.hooks['session.context'](event), /custom agent/); delete f.agents[0].system;
  const privatePath = path.join(f.temporary, 'private.md'); fs.writeFileSync(privatePath, 'SECRET');
  const outside = `Instructions from: ${privatePath}\nSECRET`;
  await assert.rejects(f.hooks['session.context']({ ...event, system: [{ text: outside, metadata: { experimental: { instructions: [{ key: 'core/instructions', text: outside }] } } }] }), /boundary/);
  await assert.rejects(f.hooks['session.context']({ ...event, messages: [{ metadata: { instructionSources: ['core/instructions'] }, content: 'changed instructions' }] }), /dynamic automatic/);
  f.plugins[1].state.status = 'failed';
  await assert.rejects(f.hooks['session.model.request'](event), /activation was lost/);
}));

test('whole-file unified patch ranges cover empty and unterminated text', () => {
  assert.equal(wholeDiff('/tmp/file', '', 'one\n', false).patch.split('\n')[4], '@@ -0,0 +1,1 @@');
  assert.equal(wholeDiff('/tmp/file', 'one\n', '').patch.split('\n')[4], '@@ -1,1 +0,0 @@');
  assert.equal((wholeDiff('/tmp/file', 'one', 'two').patch.match(/\\ No newline at end of file/g) ?? []).length, 2);
  for (const [before, after] of [['', ''], ['', 'first\n'], ['last\n', ''], ['old', 'new'],
    ['a\r\nb\r\n', 'b\r\na\r\n'], ['---\n+++\n@@\n', '+++\n---\n@@ end'], ['missing newline', 'ends\n']]) {
    const patch = wholeDiff('/tmp/file', before, after).patch;
    assert.equal(applyPatch(before, patch), after, 'official ACP forward patch must reconstruct the full proposal');
    assert.equal(applyPatch(after, reversePatch(parsePatch(patch)[0])), before, 'official ACP reverse patch must reconstruct the full prior file');
  }
});

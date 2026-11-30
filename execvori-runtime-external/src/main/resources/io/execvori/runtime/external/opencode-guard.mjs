import fs from 'node:fs';
import path from 'node:path';

const ID = 'execvori.workspace-guard';
const MAX_FILE = 65536;
const decode = new TextDecoder('utf-8', { fatal: true });
const protectedNames = new Set(['.git', '.claude', '.opencode', '.agents', '.execvori', 'opencode.json', 'opencode.jsonc']);
const instructionNames = new Set(['agents.md', 'claude.md', 'claude.local.md']);
const allowed = new Set(['read', 'edit', 'write', 'grep']);
const failure = message => { throw new Error(`Execvori: ${message}`); };

// Whole-file patches preserve exact text, including a missing final newline. ACP uses the
// official permission metadata.files contract to reconstruct complete oldText/newText previews.
export function wholeDiff(file, before, after, existed = true) {
  const lines = text => text === '' ? [] : (text.endsWith('\n') ? text.slice(0, -1) : text).split('\n');
  const oldLines = lines(before), newLines = lines(after);
  let patch = `Index: ${file}\n${'='.repeat(67)}\n--- ${file}\n+++ ${file}\n`;
  if (before !== after) {
    patch += `@@ -${oldLines.length ? 1 : 0},${oldLines.length} +${newLines.length ? 1 : 0},${newLines.length} @@\n`;
    if (oldLines.length) patch += oldLines.map(line => '-' + line).join('\n') + '\n' + (before.endsWith('\n') ? '' : '\\ No newline at end of file\n');
    if (newLines.length) patch += newLines.map(line => '+' + line).join('\n') + '\n' + (after.endsWith('\n') ? '' : '\\ No newline at end of file\n');
  }
  return { file, patch, status: existed ? 'modified' : 'added', additions: newLines.length, deletions: oldLines.length };
}

export default {
  id: ID,
  async setup(ctx) {
    const { root, proof, ticket, nonce } = ctx.options;
    if (![root, proof, ticket, nonce].every(value => typeof value === 'string' && value)) failure('missing guard parameters');
    const canonicalRoot = fs.realpathSync(root);
    if (fs.realpathSync(ctx.location.directory) !== canonicalRoot) failure('workspace mismatch');
    let active = true;
    const registrations = [], locks = new Map();
    const baseline = new Map();
    const agentShape = agent => JSON.stringify({ system: agent.system, instructions: agent.instructions,
      request: agent.request, description: agent.description });

    function scoped(value, writing = false) {
      if (typeof value !== 'string' || !value || /[\x00-\x1f\x7f]/.test(value)) return false;
      if (value.startsWith('~') || value.startsWith('$') || /^[A-Za-z][A-Za-z0-9_-]*:/.test(value) && !/^[A-Za-z]:[\\/]/.test(value)) return false;
      const target = path.resolve(canonicalRoot, value), relative = path.relative(canonicalRoot, target);
      if (path.isAbsolute(relative) || relative === '..' || relative.startsWith('..' + path.sep) || !relative) return false;
      let current = canonicalRoot;
      for (const part of relative.split(path.sep).filter(Boolean)) {
        const name = part.toLowerCase();
        if (name.endsWith('.') || name.endsWith(' ') || name.includes(':')) return false;
        if (protectedNames.has(name) || name.startsWith('.env') || writing && instructionNames.has(name)) return false;
        current = path.join(current, part);
        try {
          if (fs.lstatSync(current).isSymbolicLink()) return false;
          const rel = path.relative(canonicalRoot, fs.realpathSync(current));
          if (path.isAbsolute(rel) || rel === '..' || rel.startsWith('..' + path.sep)) return false;
          if (rel.split(path.sep).some(value => protectedNames.has(value.toLowerCase()) || value.toLowerCase().startsWith('.env'))) return false;
        } catch (error) { if (error.code !== 'ENOENT') return false; }
      }
      return true;
    }
    function target(value, writing = false) {
      if (!scoped(value, writing)) failure('path is outside the supported workspace boundary');
      return path.resolve(canonicalRoot, value);
    }
    function snapshot(file, optional = false) {
      let descriptor;
      try {
        descriptor = fs.openSync(file, fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW ?? 0));
        const info = fs.fstatSync(descriptor);
        if (!info.isFile() || info.nlink !== 1 || info.size > MAX_FILE) failure('file must be a bounded, unlinked regular UTF-8 file');
        const bytes = fs.readFileSync(descriptor);
        if (bytes.length > MAX_FILE) failure('file is too large');
        return { text: decode.decode(bytes), ino: info.ino, dev: info.dev };
      } catch (error) {
        if (optional && error.code === 'ENOENT') return null;
        throw error;
      } finally { if (descriptor !== undefined) fs.closeSync(descriptor); }
    }
    async function inventory(sessionID) {
      if (!active) failure('guard is inactive');
      const grant = JSON.parse(fs.readFileSync(ticket, 'utf8'));
      if (grant.nonce !== nonce || grant.sessionId !== sessionID) failure('unapproved provider session');
      const inventory = (await ctx.plugin.list()).data;
      if (!Array.isArray(inventory) || !inventory.some(item => item.id === ID && item.state?.status === 'active')) failure('guard activation was lost');
      for (const item of inventory) {
        if (item.id !== ID && (item.source?.type !== 'builtin' || item.state?.status !== 'active')) failure('unsupported provider plugin configuration');
      }
      const agents = (await ctx.agent.list()).data;
      if (!Array.isArray(agents)) failure('agent inventory is unavailable');
      for (const agent of agents) if (!baseline.has(agent.id) || baseline.get(agent.id) !== agentShape(agent))
        failure('custom agent context or request configuration is unsupported');
    }
    function instructionText(text, paths) {
      if (typeof text !== 'string') failure('invalid instruction text');
      // Metadata contains rendered text, not typed source paths. Parse every source marker and
      // rebuild the entire rendering from bounded canonical files; ambiguity always refuses.
      const sources = paths ?? [...text.matchAll(/^Instructions from: ([^\r\n]+)$/gm)].map(match => match[1]);
      if (!sources.length || sources.length > 64 || new Set(sources).size !== sources.length) failure('unverifiable automatic instructions');
      const reconstructed = sources.map(source => {
        const file = target(source);
        if (!path.isAbsolute(source) || file !== source) failure('non-canonical instruction source');
        const content = snapshot(file).text;
        if (/^Instructions from: /m.test(content)) failure('ambiguous instruction delimiter');
        return `Instructions from: ${source}\n${content}`;
      }).join('\n\n');
      if (reconstructed !== text) failure('automatic instruction source changed or is outside the workspace');
    }
    async function contextGuard(event) {
      await inventory(event.sessionID);
      if (event.tools && Object.keys(event.tools).some(name => !allowed.has(name))) failure('unsupported tools entered the model context');
      for (const part of event.system ?? []) {
        const instructions = part.metadata?.experimental?.instructions;
        if (instructions === undefined) continue;
        if (!Array.isArray(instructions) || instructions.map(item => item.text).filter(Boolean).join('\n\n') !== part.text)
          failure('instruction metadata no longer describes model context');
        for (const entry of instructions) {
          if (entry.key === 'core/instructions') instructionText(entry.text);
          else if (!['core/date', 'core/environment'].includes(entry.key)) failure('unsupported automatic context source');
        }
      }
      for (const message of event.messages ?? []) {
        const paths = message.metadata?.instruction?.paths;
        if (paths !== undefined) {
          if (!Array.isArray(paths) || !paths.every(item => typeof item === 'string')) failure('invalid injected instruction paths');
          const content = typeof message.content === 'string' ? message.content : (message.content ?? []).map(item => item.text ?? '').join('');
          instructionText(content, paths);
        }
        if (message.metadata?.instructionSources?.some(key => !['core/date', 'core/environment'].includes(key)))
          failure('dynamic automatic instruction changes are unsupported');
      }
    }
    async function permission(context, action, file, metadata) {
      await ctx.permission.assert({ sessionID: context.sessionID, agent: context.agent, action, resources: [file], save: [], metadata,
        source: { type: 'tool', messageID: context.messageID, id: context.id } });
    }
    async function locked(file, action) {
      const previous = locks.get(file) ?? Promise.resolve();
      let release;
      const current = new Promise(resolve => { release = resolve; });
      locks.set(file, current);
      await previous;
      try { return await action(); }
      finally { release(); if (locks.get(file) === current) locks.delete(file); }
    }
    async function execute(name, input, context) {
      await inventory(context.sessionID);
      if (context.signal?.aborted) failure('tool was canceled');
      const file = target(input.path, name === 'edit' || name === 'write');
      return await locked(file, async () => {
        if (name !== 'write' || fs.existsSync(file)) await permission(context, 'read', file);
        if (name === 'grep') await permission(context, 'grep', input.pattern);
        const before = snapshot(file, name === 'write');
        if (name === 'read' || name === 'grep') {
          const current = snapshot(target(file));
          if (current.text !== before.text || current.ino !== before.ino || current.dev !== before.dev) failure('file changed while permission was pending');
          if (name === 'read') return { output: current.text };
          // Literal search avoids a user-supplied regular expression blocking the provider event loop.
          const needle = input.caseSensitive === false ? input.pattern.toLowerCase() : input.pattern;
          const lines = current.text.split('\n'), matches = [];
          for (let index = 0; index < lines.length && matches.length < 100; index++) {
            if ((input.caseSensitive === false ? lines[index].toLowerCase() : lines[index]).includes(needle)) matches.push(`${index + 1}: ${lines[index]}`);
          }
          return { output: matches.join('\n') || 'No matches found' };
        }
        let after = input.content;
        if (name === 'edit') {
          if (typeof input.oldString !== 'string' || input.oldString === '' || input.oldString === input.newString) failure('edit requires different, nonempty exact old text');
          const occurrences = before.text.split(input.oldString).length - 1;
          if (occurrences === 0 || occurrences !== 1 && input.replaceAll !== true) failure('edit old text does not match uniquely');
          after = input.replaceAll === true ? before.text.split(input.oldString).join(input.newString) : before.text.replace(input.oldString, () => input.newString);
        }
        if (typeof after !== 'string' || Buffer.byteLength(after, 'utf8') > MAX_FILE || after.includes('\0')) failure('proposed file is not bounded UTF-8 text');
        if (before && before.text === after) return { output: 'File already has the requested content' };
        const change = wholeDiff(file, before?.text ?? '', after, before !== null);
        await permission(context, 'edit', file, { files: [change] });
        await inventory(context.sessionID);
        if (context.signal?.aborted) failure('tool was canceled');
        const current = snapshot(target(file, true), true);
        if (current?.text !== before?.text || current?.ino !== before?.ino || current?.dev !== before?.dev) failure('file changed while approval was pending');
        fs.mkdirSync(path.dirname(file), { recursive: true });
        target(file, true);
        const descriptor = fs.openSync(file, fs.constants.O_WRONLY | (fs.constants.O_NOFOLLOW ?? 0) | (before ? 0 : fs.constants.O_CREAT | fs.constants.O_EXCL), 0o600);
        try {
          const info = fs.fstatSync(descriptor);
          if (!info.isFile() || info.nlink !== 1 || before && (info.ino !== before.ino || info.dev !== before.dev)) failure('file identity changed before writing');
          fs.ftruncateSync(descriptor, 0);
          fs.writeFileSync(descriptor, after, 'utf8');
          fs.fsyncSync(descriptor);
        } finally { fs.closeSync(descriptor); }
        return { output: 'Approved file change applied', metadata: { files: [change] } };
      });
    }
    registrations.push(await ctx.agent.transform(editor => {
      baseline.clear();
      for (const agent of editor.list()) baseline.set(agent.id, agentShape(agent));
    }));
    const text = description => ({ type: 'string', description });
    const schemas = {
      read: { path: text('Explicit path to one UTF-8 file inside the authorized workspace') },
      grep: { path: text('Explicit path to one UTF-8 file'), pattern: text('Literal text to search for; no regular expressions'), caseSensitive: { type: 'boolean' } },
      write: { path: text('File to create or replace inside the workspace'), content: text('Complete proposed UTF-8 file content') },
      edit: { path: text('File inside the workspace'), oldString: text('Exact existing text; must match uniquely unless replaceAll is true'), newString: text('Replacement text'), replaceAll: { type: 'boolean' } }
    };
    registrations.push(await ctx.tool.transform(editor => {
      for (const tool of editor.list()) editor.remove(tool.id);
      for (const [name, properties] of Object.entries(schemas)) editor.add({ name,
        options: { codemode: false, permission: name === 'write' || name === 'edit' ? 'edit' : name },
        description: `Execvori scoped ${name}: one regular workspace file, at most 64 KiB. Changes require one-time complete diff approval.`,
        input: { type: 'object', properties, required: Object.keys(properties).filter(key => !['replaceAll', 'caseSensitive'].includes(key)), additionalProperties: false },
        execute: (input, context) => execute(name, input, context) });
    }));
    registrations.push(await ctx.tool.hook('execute.before', async event => {
      await inventory(event.sessionID);
      if (!allowed.has(event.tool) || event.codemode) failure('only direct scoped file tools are supported');
    }));
    registrations.push(await ctx.permission.hook('evaluate', async event => {
      await inventory(event.sessionID);
      if (event.effect === 'deny') return;
      // OpenCode's inherited grep rules match the search expression, not the file path.
      // The executor separately checks read permission on the exact canonical file first.
      if (event.action === 'grep') return;
      if (!event.resources.length || !event.resources.every(value => scoped(value, event.action === 'edit'))) event.effect = 'deny';
      else if (event.action === 'edit') event.effect = 'ask';
      else if (!['read', 'grep'].includes(event.action)) event.effect = 'deny';
      event.message = 'Execvori requires one-time review of scoped file changes';
    }));
    for (const name of ['context', 'compaction', 'generate', 'title']) registrations.push(await ctx.session.hook(name, contextGuard));
    // Catch a configuration reload or an unexpectedly absent guard before an HTTP/model request.
    registrations.push(await ctx.session.hook('model.request', event => inventory(event.sessionID)));
    fs.writeFileSync(proof, JSON.stringify({ nonce, root: canonicalRoot, guardVersion: 2 }), { mode: 0o600, flag: 'wx' });
    return async () => {
      active = false;
      try { fs.unlinkSync(proof); } catch { }
      for (const registration of registrations.reverse()) await registration.dispose();
      // Losing this per-attempt guard must stop the private provider, never continue with builtin tools.
      process.exit(78);
    };
  }
};

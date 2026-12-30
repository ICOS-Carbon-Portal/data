'use strict';

// Uploads the portal's source maps to Sentry. cpDeploy runs it after the build, on real deployments only.

const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { loadEnv } = require('vite');
const buildConf = require('../common/main/buildConf.js');

const authToken = loadEnv('production', __dirname, '').SENTRY_AUTH_TOKEN;
const release = process.env.RELEASE;
const outDir = path.resolve(buildConf.buildTarget, path.basename(__dirname));

if (!authToken) {
	console.error('SENTRY_AUTH_TOKEN is required to upload the source maps. Define it in src/main/js/portal/.env.production.local');
	process.exit(1);
}

if (!release) {
	console.error('RELEASE is required, the same one that the portal was built with. It is normally set by sbt.');
	process.exit(1);
}

// The build gave each script an ID that it reports to Sentry (see vite.config.js). Sentry matches the
// script with its source map by that ID, which sentry-cli reads from comments that the build does not
// write. So they are added to copies, leaving the built files as they are.
function prepareCopies() {
	const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'portal-sourcemaps-'));
	const scripts = fs.readdirSync(outDir).filter(name => name.endsWith('.js'));
	for (const name of scripts) {
		const code = fs.readFileSync(path.join(outDir, name), 'utf8');
		const debugId = code.match(/sentry-dbid-([0-9a-f-]{36})/)?.[1];
		const mapName = name + '.map';
		if (!debugId || !fs.existsSync(path.join(outDir, mapName))) continue;
		const map = JSON.parse(fs.readFileSync(path.join(outDir, mapName), 'utf8'));
		map.debug_id = map.debugId = debugId;
		fs.writeFileSync(path.join(dir, name), `${code}\n//# debugId=${debugId}\n`);
		fs.writeFileSync(path.join(dir, mapName), JSON.stringify(map));
	}
	if (fs.readdirSync(dir).length === 0) {
		console.error(`No scripts with Sentry IDs and source maps in ${outDir}`);
		process.exit(1);
	}
	return dir;
}

const sentryCli = require.resolve('@sentry/cli/bin/sentry-cli');
const sentryEnv = {
	...process.env,
	SENTRY_AUTH_TOKEN: authToken,
	SENTRY_URL: 'https://sentry.icos-cp.eu/',
	SENTRY_ORG: 'icos-cp',
	SENTRY_PROJECT: 'data-portal',
};

function sentry(...args) {
	execFileSync(process.execPath, [sentryCli, ...args], { env: sentryEnv, stdio: 'inherit' });
}

const copies = prepareCopies();
try {
	sentry('releases', 'new', release);
	sentry('sourcemaps', 'upload', '--release', release, copies);
	sentry('releases', 'finalize', release);
} finally {
	fs.rmSync(copies, { recursive: true, force: true });
}

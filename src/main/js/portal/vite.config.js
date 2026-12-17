const path = require('path');
const { execFileSync } = require('child_process');
const { defineConfig, loadEnv } = require('vite');
const react = require('@vitejs/plugin-react');
const { sentryVitePlugin } = require('@sentry/vite-plugin');
const buildConf = require('../common/main/buildConf.js');

const appName = path.basename(__dirname);  // 'portal'
const outDir = path.resolve(buildConf.buildTarget, appName);

// The token is shared by everyone who deploys, in the Ansible vault of the infrastructure
// repository, which cpDeploy also expects to find next to this one.
function readSentryTokenFromVault() {
	const devopsDir = path.resolve(__dirname, '../../../../../infrastructure/devops');
	const vault = execFileSync('ansible-vault', ['view', 'group_vars/all/vault.yml'], {
		cwd: devopsDir,
		encoding: 'utf8',
		stdio: ['ignore', 'pipe', 'inherit'],
	});
	return vault.match(/^vault_sentry_auth_token:\s*["']?([^"'\s]+)/m)?.[1];
}

module.exports = defineConfig(({ mode }) => {
	const env = loadEnv(mode, __dirname, '');
	const shouldUploadSourcemaps = mode === 'production' && env.SENTRY_UPLOAD === 'true';
	const authToken = shouldUploadSourcemaps ? (env.SENTRY_AUTH_TOKEN || readSentryTokenFromVault()) : undefined;
	const release = env.RELEASE;

	if (shouldUploadSourcemaps && !authToken) {
		throw new Error('A Sentry token is required when SENTRY_UPLOAD=true. Define vault_sentry_auth_token in group_vars/all/vault.yml in infrastructure, or SENTRY_AUTH_TOKEN in src/main/js/portal/.env.production.local');
	}

	if (shouldUploadSourcemaps && !release) {
		throw new Error('RELEASE is required when SENTRY_UPLOAD=true. It is normally set by SBT cpFrontendPublish.');
	}

	return {
		plugins: [
			react(),
			...(shouldUploadSourcemaps ? [sentryVitePlugin({
				authToken,
				org: 'icos-cp',
				project: 'data-portal',
				url: 'https://sentry.icos-cp.eu/',
				release: {
					name: release,
				},
			})] : []),
		],
		define: {
			'import.meta.env.VITE_SENTRY_RELEASE': JSON.stringify(release || ''),
		},
	build: {
		outDir,
		emptyOutDir: true,
		sourcemap: true,
		minify: mode === 'production',
		rollupOptions: {
			input: { portal: path.resolve(__dirname, 'main/main.tsx') },
			output: {
				entryFileNames: '[name].js',
				chunkFileNames: '[name]-[hash].js',
				assetFileNames: (assetInfo) =>
					assetInfo.name?.endsWith('.css') ? 'css/[name][extname]' : '[name][extname]',
			}
		}
	},
	css: {
		preprocessorOptions: {
			scss: {
				implementation: require('sass'),
				silenceDeprecations: ['import', 'color-functions', 'global-builtin', 'if-function'],
			}
		}
	}
	};
});

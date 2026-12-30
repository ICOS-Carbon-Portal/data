const path = require('path');
const { defineConfig, loadEnv } = require('vite');
const react = require('@vitejs/plugin-react');
const { sentryVitePlugin } = require('@sentry/vite-plugin');
const buildConf = require('../common/main/buildConf.js');

const appName = path.basename(__dirname);  // 'portal'
const outDir = path.resolve(buildConf.buildTarget, appName);

module.exports = defineConfig(({ mode }) => {
	const env = loadEnv(mode, __dirname, '');
	const release = env.RELEASE;

	return {
		plugins: [
			react(),
			// Only marks the files, so that Sentry can match them with their source maps. The maps are
			// uploaded by sentry-upload.js after the build, when cpDeploy makes a real deployment.
			...(mode === 'production' ? [sentryVitePlugin({
				sourcemaps: { disable: 'disable-upload' },
				release: { create: false, finalize: false, inject: false },
				telemetry: false,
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

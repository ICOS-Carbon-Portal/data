import config from './config';

/**
 * @param {string} queryName
 */
export function sparqlEndpointWithQueryName(queryName) {
	const url = new URL(config.sparqlEndpoint, globalThis.document?.baseURI);
	url.searchParams.set('queryName', queryName);
	return url.toString();
}

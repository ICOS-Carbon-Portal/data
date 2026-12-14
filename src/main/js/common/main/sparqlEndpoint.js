/**
 * @param {string} endpoint
 * @param {string} queryName
 */
export function sparqlEndpointWithQueryName(endpoint, queryName) {
	const url = new URL(endpoint, globalThis.document?.baseURI);
	url.searchParams.set('queryName', queryName);
	return url.toString();
}

import {sparql, SparqlResultBinding, SparqlResult, Query} from 'icos-cp-backend';
import { sparqlEndpointWithQueryName } from '../../../common/main/sparqlEndpoint';

export type NamedQuery<Mandatories extends string, Optionals extends string> =
	Query<Mandatories, Optionals> & { queryName: string };

export function sparqlFetchJson<Mandatories extends string, Optionals extends string>(
	query: NamedQuery<Mandatories, Optionals>,
	sparqlEndpoint: string
): Promise<SparqlResult<Mandatories, Optionals>> {
	return sparql<Mandatories, Optionals>(query, sparqlEndpointWithQueryName(sparqlEndpoint, query.queryName), true);
}

export function sparqlFetchAndParse<Mandatories extends string, Optionals extends string, Res extends Row<Mandatories, Optionals>>(
	query: NamedQuery<Mandatories, Optionals>,
	sparqlEndpoint: string,
	parser: (resp: SparqlResultBinding<Mandatories, Optionals>) => Res
): Promise<{colNames: (Mandatories | Optionals)[], rows: Res[]}> {

	return sparqlFetchJson<Mandatories, Optionals>(query, sparqlEndpoint)
		.then(sparqlRes => {
			try {
				return {
					colNames: sparqlRes.head.vars,
					rows: sparqlRes.results.bindings.map(parser)
				};

			} catch (err) {
				let message = (err instanceof Error) ? err.message : 'unspecified error';
				throw new Error("Failed to parse SPARQL response: " + message);
			}
		});
};

export type SparqlResponseType = 'JSON' | 'CSV' | 'XML' | 'TSV or Turtle'

export function sparqlFetch(query: { text: string, queryName: string }, sparqlEndpoint: string, sparqlResponseType: SparqlResponseType, acceptCachedResults?: boolean): Promise<Response> {
	const getType = (): string => {
		switch (sparqlResponseType) {
			case 'JSON': return 'application/json';
			case 'CSV': return 'text/csv';
			case 'XML': return 'application/xml';
			case 'TSV or Turtle': return 'text/plain';
		}
	};

	const cacheHeader: HeadersInit = acceptCachedResults
		? {} //expecting default cache behaviour from the server
		: { 'Cache-Control': 'no-cache'};
	const headers: HeadersInit = {
		'Accept': getType(),
		'Content-Type': 'text/plain'
	};

	return fetch(sparqlEndpointWithQueryName(sparqlEndpoint, query.queryName), {
		method: 'post',
		headers: new Headers({ ...cacheHeader, ...headers }),
		body: query.text
	})
		.then(resp => {
			if (resp.ok) {
				return resp;
			} else {
				return resp.text().then(txt =>
					Promise.reject(new Error(txt || resp.statusText || "Ajax response status: " + resp.status))
				);
			}
		});
}

type Parsed = string | string[] | number | boolean | Date;

type Row<Mandatories extends string, Optionals extends string> = {
	[v in Mandatories]: Parsed
} & {
	[v in Optionals]: Parsed | undefined
}

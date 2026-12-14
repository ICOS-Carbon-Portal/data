import {sparql} from 'icos-cp-backend';
import { sparqlEndpointWithQueryName } from '../../common/main/sparqlEndpoint';
import config from './config';
import commonConfig from '../../common/main/config';

export function getObjSpecInfo(specUris){
	const query = `prefix cpmeta: <${commonConfig.cpmetaOntoUri}>
		select ?spec ?specLabel ?level ?project ?projectLabel where {
		VALUES ?spec { <${specUris.filter(uri => uri != "").join("> <")}> }
		?spec rdfs:label ?specLabel .
		?spec cpmeta:hasDataLevel ?level ; cpmeta:hasAssociatedProject ?project .
		?project rdfs:label ?projectLabel .
	}`;
	return sparqlParser(query, "stats.getObjSpecInfo", "spec", ["specLabel", "level", "project", "projectLabel"]);
}

export function getStationLabels(stationUris){
	const query = `prefix cpmeta: <${commonConfig.cpmetaOntoUri}>
		select ?station ?label where{
			values ?station { <${stationUris.filter(uri => uri != "").join("> <")}> }
			?station cpmeta:hasStationId ?id ; cpmeta:hasName ?name .
			bind (concat("(", ?id, ") ", ?name) as ?label)
		}`;
	return sparqlLabels(query, "stats.getStationLabels", "station", "label");
}

export function getFileNames(dobjUris){
	const query = `prefix cpmeta: <${commonConfig.cpmetaOntoUri}>
		select * where{
			values ?dobj { <${dobjUris.filter(uri => uri != "").join("> <")}> }
			?dobj cpmeta:hasName ?fname .
		}`;
	return sparqlLabels(query, "stats.getFileNames", "dobj", "fname");
}

export function getContributorNames(contribUris){
	const query = `prefix cpmeta: <${commonConfig.cpmetaOntoUri}>
		select ?contrib ?name where{
			values ?contrib { <${contribUris.filter(uri => uri != "").join("> <")}> }
			optional{
				?contrib cpmeta:hasFirstName ?firstName .
				?contrib cpmeta:hasLastName ?lastName .
			}
			optional{?contrib cpmeta:hasName ?orgName}
			BIND(if(bound(?orgName), ?orgName, CONCAT(?firstName, " ", ?lastName)) AS ?name)
			filter(bound(?name))
		}`;
	return sparqlLabels(query, "stats.getContributorNames", "contrib", "name");
}

export function getStationCountryCodes(){
	const query = `prefix cpmeta: <${commonConfig.cpmetaOntoUri}>
		select ?station ?countryCode where{
			?station cpmeta:countryCode ?countryCode .
		}`;
	return sparqlLabels(query, "stats.getStationCountryCodes", "station", "countryCode");
}

//Returns a Promise of a dictionary-object with labels
function sparqlLabels(query, queryName, resourceVar, labelVar){

	return sparql({text: query}, sparqlEndpointWithQueryName(config.sparqlEndpoint, queryName), false).then(sparqlResults =>
		sparqlResults.results.bindings.reduce(
			(acc, curr) => {
				acc[curr[resourceVar].value] = curr[labelVar].value;
				return acc;
			},
			{}
		)
	);
}

function sparqlParser(query, queryName, key, valueKeys){

	return sparql({text: query}, sparqlEndpointWithQueryName(config.sparqlEndpoint, queryName), false).then(sparqlResults =>
		sparqlResults.results.bindings.reduce(
			(acc, curr) => {
				acc[curr[key].value] = valueKeys.reduce((acc2, currKey) => {
					acc2[currKey] = curr[currKey].value;
					return acc2;
				}, {});
				return acc;
			},
			{}
		)
	);
}

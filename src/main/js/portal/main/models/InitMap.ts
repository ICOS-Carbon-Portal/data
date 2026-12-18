import { Feature } from 'ol';
import {LabelLookup, MapProps, StationDomain, StationPos4326, StationPos4326Lookup} from './State';
import { UrlStr } from '../backend/declarations';
import {difference, throwError} from '../utils';
import {Filter, Value} from './SpecTable';
import config, { OlMapSettings } from '../config';
import { Coordinate } from 'ol/coordinate';
import VectorLayer from 'ol/layer/Vector';
import { CountriesTopo, getCountriesGeoJson } from '../backend';
import { DrawFeature, StationFilterControl } from './StationFilterControl';
import Control from 'ol/control/Control';
import Map from 'ol/Map';
import {
	BaseMapId, Copyright, countryBorderStyle, countryStyle,
	EpsgCode, getLayerWrapper,
	esriBaseMapNames,
	findLayers,
	getAvailableBaseMaps,
	getBaseMapLayers,
	getDefaultControls,
	getESRICopyRight, getLayerIcon, getLayerVisibility,
	getProjection,
	getTransformPointFn,
	LayerControl, LayerWrapper, LayerWrapperArgs,
	MapOptions,
	OLWrapper,
	PersistedMapProps, PointData,
	Popup, PopupController, ProjectionControl,
	SupportedSRIDs
} from "icos-cp-ol";
import VectorSource from 'ol/source/Vector';
import Geometry from 'ol/geom/Geometry';


export type UpdateMapSelectedSRID = (srid: SupportedSRIDs) => void
export type TransformPointFn = (lon: number, lat: number) => number[]
interface MapOptionsExpanded extends Partial<MapOptions> {
	center?: Coordinate
	hitTolerance: number
}
export interface PersistedMapPropsExtended<BMN = BaseMapId> extends PersistedMapProps<BMN> {
	drawFeatures?: DrawFeature[]
	isStationFilterCtrlActive?: boolean
}
interface Props extends UpdateProps {
	stationPos4326Lookup: StationPos4326Lookup
	labelLookup: LabelLookup
	mapRootElement: HTMLElement
	persistedMapProps: PersistedMapPropsExtended
	updatePersistedMapProps: (persistedMapProps: PersistedMapPropsExtended) => void
	updateMapSelectedSRID: UpdateMapSelectedSRID
	showWarning: (message: string) => void
	updateStationFilter: (stations: Value[]) => void
	idPrefix?: string
	iconStyles?: OlMapSettings['iconStyles']
	keepFitted?: boolean
	showDeleteRectBtns?: boolean
	hideExcludedStations?: boolean
}
interface UpdateProps {
	allStations: UrlStr[]
	selectedStations: UrlStr[]
	stationFilter: Filter
	availableStations: Value[]
	mapProps: MapProps
}
export type StationPosLookup = Record<UrlStr, { coord: number[], nameWithId: string, domain?: StationDomain }>

const countryBordersId = 'countryBorders';
const addableStationsId = 'addableStations';
const excludedStationsId = 'excludedStations';
const includedStationsId = 'includedStations';
const olMapSettings = config.olMapSettings;
const maxStationsInPopup = 3;
type StationFilterAction =
	{ kind: 'add', resultingFilter: Value[] }
	| { kind: 'remove', resultingFilter: Value[] }
	| { kind: 'unavailable' };

const stationFilterTooltips: Record<StationFilterAction['kind'], string> = {
	add: 'Add this station to filters',
	remove: 'Remove this station from filters',
	unavailable: 'Given the current filters, this station would not show any results if added'
};

export default class InitMap {
	public readonly olWrapper: OLWrapper;
	private appEPSGCode: EpsgCode;
	private mapOptions: MapOptionsExpanded;
	private popup: Popup;
	private readonly popupController: PopupController;
	private readonly layerControl: LayerControl;
	private readonly stationFilterControl: StationFilterControl;
	private allStations: UrlStr[]
	private selectedStations: UrlStr[]
	private stationFilter: Filter;
	private availableStations: Value[];
	private readonly updateStationFilter: (stations: Value[]) => void;
	private stationPosLookup: StationPosLookup
	private countriesTopo?: CountriesTopo;
	private persistedMapProps: PersistedMapPropsExtended<BaseMapId | 'Countries'>;
	private readonly getStationPosLookup: () => StationPosLookup
	private readonly idPrefix: string
	private readonly iconStyles: OlMapSettings['iconStyles']
	private readonly hideExcludedStations: boolean

	constructor(props: Props) {
		const {mapRootElement, persistedMapProps, updatePersistedMapProps} = props;

		this.persistedMapProps = persistedMapProps;
		this.idPrefix = props.idPrefix ?? '';
		this.iconStyles = props.iconStyles ?? olMapSettings.iconStyles;
		this.hideExcludedStations = props.hideExcludedStations ?? false;
		this.fetchCountriesTopo();

		this.allStations = props.allStations
		this.selectedStations = props.selectedStations
		this.stationFilter = props.stationFilter
		this.availableStations = props.availableStations
		this.updateStationFilter = props.updateStationFilter

		const srid = persistedMapProps.srid === undefined
			? olMapSettings.defaultSRID
			: persistedMapProps.srid;
		this.appEPSGCode = `EPSG:${srid}` as EpsgCode;
		const projection = getProjection(this.appEPSGCode) ?? throwError(`Projection ${this.appEPSGCode} not found`);

		this.mapOptions = {
			center: persistedMapProps.center,
			zoom: persistedMapProps.zoom,
			fitView: persistedMapProps.center === undefined && persistedMapProps.zoom === undefined,
			hitTolerance: 5
		};

		const availableBaseMaps = getAvailableBaseMaps(this.appEPSGCode, olMapSettings.baseMapFilter);
		const persistedBaseMap = availableBaseMaps.find(bm => bm.id === persistedMapProps.baseMap);
		const selectedBaseMap = persistedBaseMap?.id ?? olMapSettings.defaultBaseMap;
		const tileLayers = getBaseMapLayers(selectedBaseMap, this.appEPSGCode, olMapSettings.baseMapFilter);
		this.popup = new Popup(this.idPrefix + 'popover');

		const controls: Control[] = getDefaultControls(projection);

		const pointTransformer = getTransformPointFn("EPSG:4326", this.appEPSGCode)
		this.getStationPosLookup = () => this.allStations.reduce<StationPosLookup>(
			(acc, st) => {
				const stationPos = props.stationPos4326Lookup[st];
				if (stationPos) {
					acc[st] = {
						coord: pointTransformer(stationPos.lon, stationPos.lat),
						nameWithId: getStationNameWithId(st, stationPos, props.labelLookup),
						domain: stationPos.domain
					};
				}
				return acc;
			},
			{}
		)

		this.stationPosLookup = this.getStationPosLookup()

		this.stationFilterControl = new StationFilterControl({
			element: document.getElementById(this.idPrefix + 'stationFilterCtrl') ?? undefined,
			isActive: persistedMapProps.isStationFilterCtrlActive ?? false,
			updatePersistedMapProps,
			showDeleteRectBtns: props.showDeleteRectBtns,
			onDrawRejected: props.showWarning,
			onActiveStateToggled: isActive => this.popupController.setEnabled(!isActive)
		});
		controls.push(this.stationFilterControl);

		this.layerControl = new LayerControl({
			element: document.getElementById(this.idPrefix + 'layerCtrl') ?? undefined,
			selectedBaseMap,
			updateCtrl: this.updateLayerCtrl.bind(this)
		});
		this.layerControl.on('change', e => {
			const layerCtrl = e.target as LayerControl;
			updatePersistedMapProps({
				baseMap: layerCtrl.selectedBaseMap,
				visibleToggles: layerCtrl.visibleToggleLayerIds
			});
		});
		controls.push(this.layerControl);

		if (Object.keys(olMapSettings.sridsInMap).length > 1) {
			controls.push(this.createProjectionControl(persistedMapProps, props.updateMapSelectedSRID));
		}

		const olProps = {
			mapRootElement,
			projection,
			tileLayers,
			mapOptions: this.mapOptions,
			popupTemplate: this.popup,
			controls
		};

		// Create map component in OLWrapper. Anything that uses map must be handled after map creation
		this.olWrapper = new OLWrapper(olProps);
		this.popupController = new PopupController({
			map: this.olWrapper.map,
			popup: this.popup,
			popupOverlay: this.olWrapper.popupOverlay ?? throwError('Popup overlay is missing'),
			popupLayerFilter: layer => layer.get('interactive'),
			cursorOnlyLayers: [this.stationFilterControl.deleteRectBtnLayer],
			renderContent: features => this.renderPopupContent(features),
			getFeatureKey: feature => feature.get('id'),
			hitTolerance: this.mapOptions.hitTolerance,
			isEnabled: !this.stationFilterControl.isDrawToolActive
		});

		if (props.keepFitted)
			this.olWrapper.map.on('change:size', () => this.fitView());

		this.olWrapper.map.on("moveend", e => {
			const map = e.target as Map;
			const view = map.getView();
			updatePersistedMapProps({ center: view.getCenter(), zoom: view.getZoom() });
		});

		this.updatePoints(props.mapProps)

		const minWidth = 600;
		const width = document.getElementsByTagName('body')[0].getBoundingClientRect().width;
		if (width < minWidth) return;

		getESRICopyRight(esriBaseMapNames).then(attributions => {
			this.olWrapper.attributionUpdater = new Copyright(attributions, projection, this.idPrefix + 'baseMapAttribution', minWidth);
		});
	}

	private fitView() {
		const size = this.olWrapper.map.getSize();
		if (size === undefined || size[0] === 0 || size[1] === 0) return;

		this.olWrapper.map.getView().fit(this.olWrapper.viewParams.extent, { size });
	}

	private async fetchCountriesTopo() {
		// countriesTopo has geometric problems in SWEREF99 TM so skip it for SITES
		if (config.envri === 'SITES')
			return;

		this.countriesTopo = await getCountriesGeoJson();

		const countriesTopoBM: LayerWrapper = this.getLayerWrapper({
			id: 'countries',
			label: 'Countries',
			layerType: 'baseMap',
			geoType: 'geojson',
			data: this.countriesTopo,
			style: countryStyle,
			zIndex: 100,
			interactive: false
		});
		this.olWrapper.addGeoJson(countriesTopoBM, 'EPSG:4326', this.olWrapper.projection, this.olWrapper.viewParams.extent);

		const countriesTopoToggle: LayerWrapper = this.getLayerWrapper({
			id: countryBordersId,
			label: 'Country borders',
			layerType: 'toggle',
			geoType: 'geojson',
			data: this.countriesTopo,
			style: countryBorderStyle,
			zIndex: 100,
			interactive: false
		});
		this.olWrapper.addToggleLayers([countriesTopoToggle]);
	}

	private toggleLayerVisibility(layerId: string): boolean {
		const isFilteredOutLayer = layerId === excludedStationsId || layerId === addableStationsId;
		if (this.hideExcludedStations && isFilteredOutLayer) {
			return false;
		}

		const visibleToggles = this.persistedMapProps.visibleToggles;
		return visibleToggles === undefined || visibleToggles.includes(layerId)
	}

	private createProjectionControl(persistedMapProps: PersistedMapPropsExtended, updateMapSelectedSRID: UpdateMapSelectedSRID) {
		return new ProjectionControl({
			element: document.getElementById(this.idPrefix + 'projSwitchCtrl') ?? undefined,
			supportedSRIDs: olMapSettings.sridsInMap,
			selectedSRID: persistedMapProps.srid ?? olMapSettings.defaultSRID,
			switchProjAction: updateMapSelectedSRID
		});
	}

	private updatePoints(mapProps: MapProps) {
		const stationFilter = this.stationFilter;
		const availableStations = new Set(this.availableStations);
		const isAddable = (station: UrlStr) => stationFilter !== null
			&& getStationFilterAction(station, stationFilter, availableStations).kind === 'add';

		const addableUris: UrlStr[] = [];
		const excludedUris: UrlStr[] = [];
		for (const station of difference(this.allStations, this.selectedStations)) {
			if (isAddable(station)) {
				addableUris.push(station);
			} else {
				excludedUris.push(station);
			}
		}

		const excludedStations = createPointData(excludedUris, this.stationPosLookup);
		const includedStations = createPointData(this.selectedStations, this.stationPosLookup);

		const excludedStationsToggle: LayerWrapper = this.getLayerWrapper({
			id: excludedStationsId,
			label: 'Station filtered out',
			layerType: 'toggle',
			geoType: 'point',
			data: excludedStations,
			style: this.iconStyles.excludedStation,
			zIndex: 110,
			interactive: true
		});
		const includedStationsToggle: LayerWrapper = this.getLayerWrapper({
			id: includedStationsId,
			label: 'Station',
			layerType: 'toggle',
			geoType: 'point',
			data: includedStations,
			style: this.iconStyles.includedStation,
			zIndex: 120,
			interactive: true
		});

		if (stationFilter === null) {
			findLayers(this.olWrapper.map, layer => layer.get('id') === addableStationsId)
				.forEach(layer => this.olWrapper.map.removeLayer(layer));
		}

		const addableStationsToggles: LayerWrapper[] = stationFilter === null ? [] : [this.getLayerWrapper({
			id: addableStationsId,
			label: 'Station filtered out, can be added',
			layerType: 'toggle',
			geoType: 'point',
			data: createPointData(addableUris, this.stationPosLookup),
			style: this.iconStyles.addableStation,
			zIndex: 115,
			interactive: true
		})];

		this.olWrapper.addToggleLayers([includedStationsToggle, ...addableStationsToggles, excludedStationsToggle]);

		this.layerControl.updateCtrl();
		this.stationFilterControl.reDrawFeaturesFromMapProps(mapProps)
	}

	getLayerWrapper({id, label, layerType, geoType, data, style, zIndex, interactive}: Omit<LayerWrapperArgs, 'visible'>): LayerWrapper {
		const visible = layerType === 'toggle'
			? getLayerVisibility(this.olWrapper.map, id, this.toggleLayerVisibility(id))
			: getLayerVisibility(this.olWrapper.map, id, this.persistedMapProps.baseMap === id);

		return getLayerWrapper({
			id,
			label,
			layerType,
			visible,
			geoType,
			data,
			style,
			zIndex,
			interactive
		});
	}

	incomingPropsUpdated(props: UpdateProps): void {
		const stationListIsSame = Filter.areEqual(this.allStations, props.allStations)
		const spatFilterIsSame = Filter.areEqual(this.selectedStations, props.selectedStations)
		const stationFilterIsSame = Filter.areEqual(this.stationFilter, props.stationFilter)
		const availableStationsAreSame = Filter.areEqual(this.availableStations, props.availableStations)

		if(stationListIsSame && spatFilterIsSame && stationFilterIsSame && availableStationsAreSame) {
			return
		}

		this.allStations = props.allStations
		this.selectedStations = props.selectedStations
		this.stationFilter = props.stationFilter
		this.availableStations = props.availableStations

		if(!stationListIsSame){
			this.stationPosLookup = this.getStationPosLookup()
		}

		this.updatePoints(props.mapProps)
		this.popupController.rerender()
	}

	destroy(): void {
		this.popupController.destroy()
		this.olWrapper.destroyMap()
	}

	baseMapUpdated(baseMap: PersistedMapPropsExtended['baseMap']): void {
		if (baseMap === undefined || baseMap === this.layerControl.selectedBaseMap) return;

		const isAvailableInProjection = this.layerControl.baseMaps.some(bm => bm.get('id') === baseMap);
		if (!isAvailableInProjection) return;

		this.layerControl.toggleBaseMaps(baseMap);
		this.persistedMapProps = {...this.persistedMapProps, baseMap};
		this.layerControl.updateCtrl();
	}

	updateLayerCtrl(self: LayerControl): () => void {
		const createId = (ctrlType: 'radio' | 'toggle', layerId: string) =>
			this.idPrefix + self.createId(ctrlType, layerId);
		const baseMapGroupName = this.idPrefix + 'basemap';

		return () => {
			if (self.map === undefined)
				return;

			self.layersDiv.innerHTML = '';
			const baseMaps = self.baseMaps;
			const toggles = self.toggles;

			if (baseMaps.length) {
				const root = document.createElement('div');
				root.setAttribute('class', 'ol-layer-control-basemaps');
				const lbl = document.createElement('label');
				lbl.innerHTML = 'Base maps';
				root.appendChild(lbl);

				baseMaps.forEach(bm => {
					const row = document.createElement('div');
					const id = createId('radio', bm.get('id'));

					const radio = document.createElement('input');
					radio.setAttribute('id', id);
					radio.setAttribute('name', baseMapGroupName);
					radio.setAttribute('type', 'radio');
					radio.setAttribute('style', 'margin:0px 5px 0px 0px;');
					if (bm.getVisible()) {
						radio.setAttribute('checked', 'true');
					}
					radio.addEventListener('change', () => self.toggleBaseMaps(bm.get('id')));
					row.appendChild(radio);

					const lbl = document.createElement('label');
					lbl.setAttribute('for', id);
					lbl.innerHTML = bm.get('label');
					row.appendChild(lbl);

					root.appendChild(row);
				});

				self.layersDiv.appendChild(root);
			}

			if (toggles.length) {
				const addToggleLayer = (toggleLayer: VectorLayer<VectorSource<Feature<Geometry>>>) => {
					const legendItem = getLayerIcon(toggleLayer);
					const row = document.createElement('div');
					row.setAttribute('style', 'display:table;');
					const id = createId('toggle', toggleLayer.get('id'));

					const toggle = document.createElement('input');
					toggle.setAttribute('id', id);
					toggle.setAttribute('type', 'checkbox');
					toggle.setAttribute('style', 'display:table-cell;');
					if (toggleLayer.getVisible()) {
						toggle.setAttribute('checked', 'true');
					}
					toggle.addEventListener('change', () => self.toggleLayers(toggleLayer.get('id'), toggle.checked));
					row.appendChild(toggle);

					if (legendItem) {
						const legendItemContainer = document.createElement('span');
						legendItemContainer.setAttribute('style', 'display:table-cell; width:21px; text-align:center;');
						legendItem.id = id.replace('toggle', 'canvas');
						legendItem.setAttribute('style', 'vertical-align:sub; margin-right:unset;');
						legendItemContainer.appendChild(legendItem);
						row.appendChild(legendItemContainer);
					} else {
						const emptyCell = document.createElement('span');
						emptyCell.setAttribute('style', 'display:table-cell; width:5px;');
						row.appendChild(emptyCell);
					}

					const lbl = document.createElement('label');
					lbl.setAttribute('for', id);
					lbl.setAttribute('style', 'display:table-cell;');

					const lblTxt = document.createElement('span');
					lblTxt.innerHTML = toggleLayer.get('label');
					lbl.appendChild(lblTxt);
					row.appendChild(lbl);

					root.appendChild(row);
				};

				const root = document.createElement('div');
				root.setAttribute('class', 'ol-layer-control-toggles');
				const lbl = document.createElement('label');
				lbl.innerHTML = 'Layers';
				root.appendChild(lbl);

				toggles
					.filter(toggleLayer => toggleLayer.get('id') === countryBordersId)
					.forEach(toggleLayer => addToggleLayer(toggleLayer as VectorLayer<VectorSource<Feature<Geometry>>>));
				toggles
					.filter(toggleLayer => toggleLayer.get('id') !== countryBordersId)
					.forEach(toggleLayer => addToggleLayer(toggleLayer as VectorLayer<VectorSource<Feature<Geometry>>>));

				self.layersDiv.appendChild(root);
			}
		};
	}

	private renderPopupContent(features: Feature[]): Node {
		const stations: UrlStr[] = features.map(feature => feature.get('id'));
		const availableStations = new Set(this.availableStations);

		const shownStations = stations.slice(0, maxStationsInPopup);
		const otherStationsCount = stations.length - shownStations.length;
		const stationSections = shownStations.flatMap(station => [
			createStationHeading(station, this.stationPosLookup[station]),
			createContentRecord(createStationFilterButton(
				getStationFilterAction(station, this.stationFilter, availableStations),
				this.updateStationFilter
			))
		]);
		const zoomInRecords = otherStationsCount > 0
			? [createContentRecord(createElement('span', 'fst-italic', `Zoom in to view ${otherStationsCount} other station${otherStationsCount === 1 ? '' : 's'}`))]
			: [];
		return createElement('div', 'ol-popup-content', ...stationSections, ...zoomInRecords);
	}

	get appDisplayEPSGCode() {
		return this.appEPSGCode;
	}
}

function createPointData(stations: Value[], stationPosLookup: StationPosLookup): PointData[] {
	return stations.reduce<PointData[]>((acc, st) => {
		if (st && stationPosLookup[st]) {
			acc.push({
				coord: stationPosLookup[st].coord,
				attributes: { id: st }
			});
		}
		return acc;
	}, []);
};

function getStationNameWithId(station: UrlStr, stationPos: StationPos4326, labelLookup: LabelLookup): string {
	if (stationPos.name === undefined) {
		return labelLookup[station]?.label ?? station;
	} else if (config.features.displayStationIds && stationPos.id !== undefined) {
		return `${stationPos.name} (${stationPos.id})`;
	}
	return stationPos.name;
}

function createElement<K extends keyof HTMLElementTagNameMap>(tagName: K, className: string, ...children: (Node | string)[]): HTMLElementTagNameMap[K] {
	const element = document.createElement(tagName);
	element.className = className;
	element.append(...children);
	return element;
}

function createContentRecord(content: Node | string): HTMLDivElement {
	return createElement('div', 'ol-popup-content-record', content);
}

function createStationHeading(station: UrlStr, stationPos: StationPosLookup[UrlStr] | undefined): HTMLDivElement {
	const stationPageLink = document.createElement('a');
	stationPageLink.href = station;
	stationPageLink.textContent = stationPos?.nameWithId ?? station;

	const domainText = stationPos?.domain === undefined ? [] : [` - ${stationPos.domain}`];

	return createElement('div', 'ol-popup-subheader', stationPageLink, ...domainText);
}

function createStationFilterButton(action: StationFilterAction, updateStationFilter: (stations: Value[]) => void): HTMLElement {
	const tooltip = stationFilterTooltips[action.kind];
	const isRemove = action.kind === 'remove';
	const icon = createElement('i', isRemove ? 'fas fa-minus me-1' : 'fas fa-plus me-1');
	icon.setAttribute('aria-hidden', 'true');
	const label = isRemove ? 'Remove from filters' : 'Add to filters';

	const buttonClassName = action.kind === 'unavailable'
		? 'btn btn-secondary btn-sm'
		: 'btn btn-primary btn-sm';
	const button = createElement('button', buttonClassName, icon, label);
	button.type = 'button';

	if (action.kind === 'unavailable') {
		button.disabled = true;
		// Disabled buttons get no pointer events, so wrapper required
		const tooltipWrapper = createElement('span', 'd-inline-block', button);
		tooltipWrapper.title = tooltip;
		return tooltipWrapper;
	}

	button.title = tooltip;
	button.addEventListener('click', () => updateStationFilter(action.resultingFilter));
	return button;
}

function getStationFilterAction(station: Value, stationFilter: Filter, availableStations: ReadonlySet<Value>): StationFilterAction {
	if (stationFilter !== null && stationFilter.includes(station)) {
		return { kind: 'remove', resultingFilter: stationFilter.filter(filteredStation => filteredStation !== station) };
	} else if (!availableStations.has(station)) {
		return { kind: 'unavailable' };
	}
	return { kind: 'add', resultingFilter: [...(stationFilter ?? []), station] };
}

import Control, { Options } from 'ol/control/Control';
import Map from 'ol/Map';
import Draw, { createBox, DrawEvent } from 'ol/interaction/Draw';
import VectorSource from 'ol/source/Vector';
import VectorLayer from 'ol/layer/Vector';
import * as condition from 'ol/events/condition';
import Select, { SelectEvent } from 'ol/interaction/Select';
import { Collection, Feature } from 'ol';
import Point from 'ol/geom/Point';
import Style from 'ol/style/Style';
import Text from 'ol/style/Text';
import Fill from 'ol/style/Fill';
import Geometry from 'ol/geom/Geometry';
import { PersistedMapPropsExtended } from './InitMap';
import Polygon from 'ol/geom/Polygon';
import { Coordinate } from 'ol/coordinate';
import { MapProps} from './State';
import { drawRectBoxToCoords } from '../utils';
import { intersects } from 'ol/extent';

export interface DrawFeature {
	id: Symbol
	type: string
	coords: Coordinate[][]
}

export interface StationFilterControlOptions extends Options {
	isActive: boolean
	updatePersistedMapProps: (mapProps: PersistedMapPropsExtended) => void
	onDrawRejected: (message: string) => void
	onActiveStateToggled: (isActive: boolean) => void
	showDeleteRectBtns?: boolean
}

enum DrawEventType {
	DRAWSTART = 'drawstart',
	DRAWEND = 'drawend',
	DRAWABORT = 'drawabort',
}

const delIconOffsetX = -13;
const delIconOffsetY = 13;

const iconStyle = new Style({
	text: new Text({
		offsetX: delIconOffsetX,
		offsetY: delIconOffsetY,
		font: '18px "Font Awesome 6 Free"',
		text: '\uf2ed',
		padding: [-2, -1, 0, 1],
		backgroundFill: new Fill({ color: 'WhiteSmoke' })
	}),

});

export class StationFilterControl extends Control {
	private controlButton: HTMLButtonElement;
	private drawSource: VectorSource;
	private draw: Draw;
	private drawLayer: VectorLayer<VectorSource<Feature<Geometry>>>;
	private deleteRectBtnSource: VectorSource;
	public readonly deleteRectBtnLayer: VectorLayer<VectorSource<Feature<Geometry>>>;
	private isActive: boolean = false;
	private selects: Record<string, Select> = {};
	private drawFeatures: DrawFeature[] = [];
	private updatePersistedMapProps: (mapProps: PersistedMapPropsExtended) => void;
	private readonly onDrawRejected: (message: string) => void;
	private readonly onActiveStateToggled: (isActive: boolean) => void;

	constructor(options: StationFilterControlOptions) {

		super({
			element: options.element,
			target: options.target,
		});

		this.isActive = options.isActive;
		this.updatePersistedMapProps = options.updatePersistedMapProps;
		this.onDrawRejected = options.onDrawRejected;
		this.onActiveStateToggled = options.onActiveStateToggled;

		this.controlButton = this.drawCtrlBtn();
		this.setTooltip();

		this.deleteRectBtnSource = new VectorSource();
		this.deleteRectBtnLayer = new VectorLayer({
			source: this.deleteRectBtnSource,
			visible: options.showDeleteRectBtns ?? true,
			zIndex: 410
		});

		this.drawSource = new VectorSource({ wrapX: false });
		this.drawLayer = new VectorLayer({ source: this.drawSource, zIndex: 400 });
		this.draw = new Draw({
			type: 'Circle',
			geometryFunction: createBox(),
		});
		this.draw.on('drawend', this.addDrawFeatureAndUpdate.bind(this));

		this.initSelects();
	}

	private updateApp() {
		this.updatePersistedMapProps({ drawFeatures: this.drawFeatures });
	}

	private initSelects() {
		this.selects.drawSelect = new Select({
			condition: condition.pointerMove,
			layers: [this.drawLayer, this.deleteRectBtnLayer],
			multi: true,
			hitTolerance: 2
		});
		this.selects.drawSelect.on('select', ev => {
			const map = this.getMap();
			const style = (map?.getTarget() as HTMLElement).style;
			const { features, numberOfFeatures } = this.initSelectEvent(ev);

			if (numberOfFeatures === 0) {
				style.cursor = 'default';
				map?.addInteraction(this.draw);
			} else if (numberOfFeatures === 1) {
				style.cursor = 'default';
				map?.removeInteraction(this.draw);
			} else {
				map?.removeInteraction(this.draw);
				features.forEach(feature => {
					if (feature.get('type') !== 'stationFilterRect') {
						style.cursor = 'pointer';
						feature.setStyle(iconStyle);
					}
				});
			}
		});

		this.selects.deleteRectSelect = new Select({
			condition: condition.click,
			layers: [this.deleteRectBtnLayer],
			multi: false,
			style: iconStyle,
			hitTolerance: 2
		});
		this.selects.deleteRectSelect.on('select', ev => {
			const { features } = this.initSelectEvent(ev);

			features.forEach(delBtnFeature => {
				const rectFeatures = this.drawSource.getFeatures().filter(drawRect => drawRect.get('id') === delBtnFeature.get('id'));

				if (rectFeatures.length < 1)
					return;

				const rectFeature = rectFeatures[0];
				this.drawSource.removeFeature(rectFeature);
				this.deleteRectBtnSource.removeFeature(delBtnFeature);
				this.removeDrawFeature(rectFeature.get('id'));
			});
		});
	}

	get isDrawToolActive(): boolean {
		return this.isActive;
	}

	setMap(map: Map) {
		super.setMap(map);
		map.addLayer(this.drawLayer);
		map.addLayer(this.deleteRectBtnLayer);
		map.addInteraction(this.selects.deleteRectSelect);
		this.setActiveState(this.isActive);
	}

	reDrawFeaturesFromMapProps(mapProps: MapProps) {
		if (mapProps.rects === undefined || mapProps.rects.length === this.drawFeatures.length) return;

		this.removeAllDrawFeatures();
		this.removeAllDeleteRectBtns();
		this.drawFeatures = [];

		mapProps.rects.forEach(rect => {
			const geometry = new Polygon([drawRectBoxToCoords(rect)]);
			const feature = new Feature({ geometry });
			this.addDrawFeature(new DrawEvent(DrawEventType.DRAWEND, feature));
		});

		this.setActiveState(this.isActive);
	}

	private addDrawFeature(ev: DrawEvent) {
		ev.feature.setProperties({ id: Symbol(), type: 'stationFilterRect' });
		this.drawSource.addFeature(ev.feature);
		this.addDeleteFilterRectBtn(ev.feature);
		const drawFeature = featureToDrawFeature(ev.feature);
		this.drawFeatures.push(drawFeature);
	}

	private addDrawFeatureAndUpdate(ev: DrawEvent) {
		if (this.overlapsExistingRect(ev.feature)) {
			this.onDrawRejected('Filter rectangles cannot overlap');
			return;
		}

		this.addDrawFeature(ev);
		this.updateApp();
	}

	private overlapsExistingRect(newRect: Feature<Geometry>): boolean {
		const newRectExtent = newRect.getGeometry()!.getExtent();

		return this.drawSource.getFeatures().some(existingRect =>
			intersects(
				newRectExtent,
				existingRect.getGeometry()!.getExtent()
			)
		);
	}

	private removeAllDeleteRectBtns() {
		this.deleteRectBtnSource.clear(true);
	}

	private removeAllDrawFeatures() {
		this.drawSource.clear(true);
	}

	private removeDrawFeature(id: Symbol) {
		const idx = this.drawFeatures.findIndex(f => f.id === id);
		this.drawFeatures.splice(idx, 1);
		this.updateApp();
	}

	private initSelectEvent(ev: SelectEvent) {
		const features: Collection<Feature> = ev.target.getFeatures();
		const numberOfFeatures = features.getLength();
		return {
			features,
			numberOfFeatures
		};
	}

	private drawCtrlBtn() {
		const controlButton = document.createElement('button');
		controlButton.className = 'draw-rect';
		controlButton.onclick = this.onBtnClick.bind(this);

		const rectangleIcon = document.createElement('div');
		rectangleIcon.className = 'draw-rect-icon';
		controlButton.append(rectangleIcon);

		this.element.appendChild(controlButton);
		return controlButton;
	}

	private setTooltip() {
		const tooltip = `Tool for drawing rectangles to filter stations is ${this.isActive ? 'ON' : 'OFF'}`;
		this.controlButton.setAttribute('title', tooltip);
	}

	private addDeleteFilterRectBtn(feature: Feature<Geometry>) {
		const extent = feature.getGeometry()?.getExtent();
		if (extent === undefined) return;

		const iconFeature = new Feature({
			geometry: new Point(extent.slice(2))
		});
		iconFeature.set('id', feature.get('id'));

		iconFeature.setStyle(iconStyle);
		this.deleteRectBtnSource.addFeature(iconFeature);
	}

	private onBtnClick(ev: MouseEvent) {
		this.setActiveState(!this.isActive);
		this.updatePersistedMapProps({ isStationFilterCtrlActive: this.isActive });
		this.setTooltip();
		this.onActiveStateToggled(this.isActive);
	}

	private setActiveState(newActiveState: boolean) {
		const map = this.getMap();

		if (newActiveState) {
			map?.addInteraction(this.draw);
			this.element.classList.add('draw-tool-active');
			map?.addInteraction(this.selects.drawSelect);

		} else {
			this.draw.abortDrawing();
			map?.removeInteraction(this.draw);
			this.element.classList.remove('draw-tool-active');
			map?.removeInteraction(this.selects.drawSelect);
		}

		this.isActive = newActiveState;
	}
}

function featureToDrawFeature(feature: Feature<Geometry>): DrawFeature {
	const geom = <Polygon>feature.getGeometry();
	const coords = geom.getCoordinates();

	return {
		id: feature.get('id'),
		type: feature.get('type'),
		coords
	};
}

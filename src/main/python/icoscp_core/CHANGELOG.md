# Changelog

All notable changes to `icoscp_core` are documented in this file.

The format is based on
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

## [0.3.14] — YYYY-MM-DD

### Changed

- Regenerated `metacore.py` from updated Scala backend: restored
  `Network` class, added Bologna and Milano city networks,
  `operationalPeriod` field, and support for multiple documentation
  objects

### Fixed

- Type annotation issue in `cpb.py`

## [0.3.13] — 2026-08-24

### Fixed

- URI protocol rewriting in data object queries now respects the
  repository's metadata URI scheme

## [0.3.12] — 2026-05-06

### Changed

- Regenerated `metacore.py` from updated Scala backend
- Switched build backend from flit to hatch

### Fixed

- Resolved regex flag columns to actual column names in data object
  queries

## [0.3.11] — 2025-09-26

### Fixed

- Removed upper bound on NumPy dependency, now supports NumPy 2+
- Fixed station URI handling by converting between `http` and `https`
  where needed

## [0.3.10] — 2025-04-16

### Added

- Boolean value format support in CPB binary codec (contributed by
  Oleg Mirzov)

### Fixed

- Circular import issue
- Older bug in `cpb.py` that kept booleans as `int8`

## [0.3.9] — 2025-01-29

This version was released as part of a merge that bundled changes from
0.3.7 through 0.3.9.

### Added

- Best-effort user reporting for Jupyter CPB access

### Changed

- Simplified SPARQL query by removing `filter exists` inside `optional`
- Overhauled HTTP request handling

### Fixed

- Improved error message when fetching data object content without
  having accepted license terms
- Several type annotation issues

## [0.3.6] — 2024-09-12

### Added

- `parentCollections` property on `StaticCollection` class (through
  automatic code import from meta-core Scala lib jar)
- `coverage` property on `StaticCollection` (manually re-declared as
  `Optional[GeoFeatureWithGeo]` to include GeoJSON)
- Code examples for `meta.get_collection_meta` updated accordingly

### Changed

- `StaticCollection.members` property content made more lightweight
  when sub-collections are present (server change, applied through
  automatic code import). Values can now be either
  `PlainStaticObject` or `PlainStaticCollection`, both lightweight
  classes with different fields (`name` vs `title`, respectively).
  Test at runtime as collections can contain both objects and other
  collections.

## [0.3.5] — 2024-08-23

### Added

- `auth` property on `DataClient`
- `format` field on `DobjSpecLite` with class documentation

### Changed

- Restricted NumPy dependency to `< 2` to avoid compatibility issues
- Updated README

## [0.3.4] — 2024-04-12

### Added

- `get_collection_meta` method on `MetaClient`

### Fixed

- Corrected CP ontology URLs from HTTPS to HTTP
- Typo in date format post-processing
- Minor error message and documentation improvements around
  authentication

## [0.3.3] — 2024-03-07

### Changed

- Improved ergonomics and documentation for geo features

### Fixed

- `polygon_to_wkt` function

## [0.3.2] — 2024-03-07

### Added

- Geographic filtering support for data object queries
- New bootstrap method
- Geo filter usage example

### Changed

- Updated README introductory section

## [0.3.1] — 2024-02-15

### Added

- `py.typed` marker files for type checker support
- ICOS-specific `station_class_lookup()` method
- Expanded `MetaClient` and `DataClient` documentation

### Fixed

- README documentation formatting

## [0.3.0] — 2023-11-22

### Fixed

- Ensured more consistent endianness of returned arrays in CPB codec

## [0.2.3] — 2023-11-20

### Changed

- Removed `requests` dependency in favor of built-in `urllib`
- Improved binary fetch performance
- Refactored HTTP module for more systematic request handling

## [0.2.2] — 2023-10-20

### Added

- Documentation for data fetch workflow

### Changed

- Injected flag columns in non-batch data fetch
- Set bad values to NaN by default

## [0.2.1] — 2023-10-18

### Added

- Byte swap for little-endian systems for pandas compatibility
- Flag columns for batch data fetch with good/bad flag filtering
  support
- Updated `DataClient` documentation

### Changed

- Made all dataclasses frozen (immutable)

### Fixed

- Person/role metadata

## [0.2.0] — 2023-10-11

### Added

- CPB file access event logging (usage statistics reporting)
- `GeoFeature` class extensions with `geo` field
- Basic support for deployment on Jupyter environments
- Improved authentication documentation

### Changed

- Switched to NumPy for CPB binary parsing

## [0.1.2] — 2023-10-05

### Added

- Batch-fetching of binary tabular data
- Method to fetch binary of single data object
- Enhanced `DataObjectLite` and `StationLite` classes
- Unicode and time type conversion
- Improved `MetaClient` documentation

### Changed

- Refactored CPB binary fetch/parse code
- Refactored bootstrapping to hide `envri` module

## [0.1.1] — 2023-09-21

### Added

- `MetaClient.list_data_objects` method
- CSV fetch method
- Custom HTTP response stream support
- Station list query support
- Role metadata types
- Examples, documentation, and bootstrapping utilities
- Included `metacore.py` in flit build
- Prepared for initial PyPI publishing

## [0.1.0] — 2023-09-14

### Added

- Initial release
- New folder structure with flit build system

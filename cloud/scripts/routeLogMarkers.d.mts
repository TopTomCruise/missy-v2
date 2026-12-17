/** `scripts/routeLogMarkers.mjs` 的型別（tsc 檢查測試時用得到）。 */

export interface RouteRegistration {
  readonly method: string;
  readonly path: string;
  readonly name: string | null;
  readonly line: number;
  /** 這條路由自己的日誌標記在原始碼的位置；`null` 代表找不到標記。 */
  readonly markerStart: number | null;
  readonly markerEnd: number | null;
}

export interface RouteLogMarkerReport {
  readonly routes: readonly RouteRegistration[];
  readonly problems: readonly string[];
}

export function parseRouteNames(logSource: string): string[];

export function checkRouteLogMarkers(input: {
  readonly appSource: string;
  readonly logSource: string;
}): RouteLogMarkerReport;

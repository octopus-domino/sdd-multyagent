export type Point={x:number;y:number};
export type Obstacle={id:string;x:number;y:number;width:number;height:number;round?:boolean};
export type Edge={id:string;source:string;target:string};
export type RouteResult={routes:Record<string,Point[]>;failed:string[]};
export function segmentHits(a:Point,b:Point,r:Obstacle):boolean;
export function routeOrthogonal(shapes:Obstacle[],edges:Edge[],clearance?:number):RouteResult;
export function labelPosition(points:Point[],width:number,height:number,obstacles:Obstacle[],allPaths:Point[][]):Omit<Obstacle,"id">|null;

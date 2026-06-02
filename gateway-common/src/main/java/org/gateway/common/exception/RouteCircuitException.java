package org.gateway.common.exception;

public class RouteCircuitException extends GatewayBusinessException {
    public RouteCircuitException(String routeId) {
        super(503, "Route " + routeId + " is currently unavailable due to circuit breaker");
    }
}

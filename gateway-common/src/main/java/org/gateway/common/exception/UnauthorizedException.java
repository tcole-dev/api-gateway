package org.gateway.common.exception;

/**
 * 未认证401错误
 * 在认证过滤器中未通过认证抛出
 */
public class UnauthorizedException extends GatewayBusinessException {

    public UnauthorizedException() {
        super(401, "Unauthorized");
    }

    public UnauthorizedException(String message) {
        super(401, message);
    }
}

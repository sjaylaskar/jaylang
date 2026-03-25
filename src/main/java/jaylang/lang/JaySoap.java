/**
 * Copyright Reserved - <a href=https://in.linkedin.com/in/subhajoylaskar>Subhajoy Laskar</a>.
 */
package jaylang.lang;

import java.util.LinkedHashMap;
import java.util.Map;

public final class JaySoap {
    private JaySoap() {
    }

    public static String envelope(String namespace, String bodyXml) {
        String ns = namespace == null || namespace.isBlank() ? "urn:jaylang" : namespace;
        String body = bodyXml == null ? "" : bodyXml;
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
                + "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\" xmlns:tns=\"" + ns + "\">"
                + "<soap:Body>" + body + "</soap:Body>"
                + "</soap:Envelope>";
    }

    public static JayHttp.TextResponse call(String endpoint, String soapAction, String bodyXml) {
        return call(endpoint, soapAction, bodyXml, "text/xml; charset=utf-8");
    }

    public static JayHttp.TextResponse call12(String endpoint, String action, String bodyXml) {
        String contentType = "application/soap+xml; charset=utf-8";
        if (action != null && !action.isBlank()) {
            contentType = contentType + "; action=\"" + action + "\"";
        }
        return call(endpoint, action, bodyXml, contentType);
    }

    private static JayHttp.TextResponse call(String endpoint, String soapAction, String bodyXml, String contentType) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "text/xml, application/soap+xml, application/xml");
        if (soapAction != null && !soapAction.isBlank() && contentType.startsWith("text/xml")) {
            headers.put("SOAPAction", soapAction);
        }
        return JayHttp.request("POST", endpoint, contentType, bodyXml, headers);
    }
}

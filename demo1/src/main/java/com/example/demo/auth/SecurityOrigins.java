package com.example.demo.auth;

import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.HttpServletRequest;

@Component
public class SecurityOrigins {
    private final Set<String> trusted;
    public SecurityOrigins(@Value("${app.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173,http://[::1]:5173}") String origins,
                           @Value("${app.auth.public-origin:}") String publicOrigin) {
        trusted=Arrays.stream((origins+","+publicOrigin).split(","))
                .map(String::strip).filter(s->!s.isEmpty())
                .map(s->{
                    String n=normalize(s);
                    if(n==null) throw new IllegalArgumentException("CORS origins must be exact http(s) origins");
                    return n;
                }).collect(Collectors.toUnmodifiableSet());
    }
    public String[] corsOrigins() { return trusted.toArray(String[]::new); }
    public boolean allowed(HttpServletRequest req) {
        String origin=req.getHeader("Origin");
        if (origin==null) return true; // explicit custom guard is mandatory; e.g. non-browser API clients.
        String n=normalize(origin);
        if (n==null) return false;
        if (trusted.contains(n)) return true;
        // Browser-controlled origin cannot spoof the request host; public-origin handles reverse proxies.
        String host=req.getServerName();
        if (host.contains(":") && !host.startsWith("[")) host="["+host+"]";
        return n.equals(normalize(req.getScheme()+"://"+host+":"+req.getServerPort()));
    }
    private static String normalize(String origin) {
        try {
            URI u=URI.create(origin);
            String scheme=u.getScheme();
            if (scheme==null || !Set.of("http","https").contains(scheme.toLowerCase(Locale.ROOT))
                || u.getHost()==null || u.getRawUserInfo()!=null || u.getRawQuery()!=null
                || u.getRawFragment()!=null || (u.getRawPath()!=null && !u.getRawPath().isEmpty())
                || u.getPort()==0 || u.getPort()>65535) return null;
            scheme=scheme.toLowerCase(Locale.ROOT);
            int port=u.getPort();
            String host=u.getHost().toLowerCase(Locale.ROOT);
            if(host.contains(":") && !host.startsWith("[")) host="["+host+"]";
            return scheme+"://"+host+((port<0 || (port==443 && scheme.equals("https")) || (port==80 && scheme.equals("http")))?"":":"+port);
        } catch (IllegalArgumentException invalid) { return null; }
    }
}

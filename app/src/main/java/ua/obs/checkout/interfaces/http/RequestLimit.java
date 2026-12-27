package ua.obs.checkout.interfaces.http;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Anyone may post here, so a body must state its size, and the size must be small. Tomcat itself limits only forms. */
@Component
class RequestLimit extends OncePerRequestFilter {
    private static final int MAX = 65_536;
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        long length = request.getContentLengthLong();
        if (request.getMethod().equals("POST") && length < 0 || length > MAX) { response.setStatus(length < 0 ? 411 : 413); response.setHeader("Connection", "close"); return; }
        chain.doFilter(request, response);
    }
}

package io.github.reporting.server.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/** Shows a page for an unknown address. Under "/api" the answer stays JSON, like all errors of the API. */
@ControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
class UnknownAddressAdvice {

    @ExceptionHandler
    String unknownAddress(NoResourceFoundException e, HttpServletRequest request, HttpServletResponse response,
            Model model) throws NoResourceFoundException {
        if (request.getRequestURI().startsWith(request.getContextPath() + "/api/")) {
            throw e; // handled by Spring
        }
        response.setStatus(404);
        model.addAttribute("message", "There is no page at this address");
        return "problem";
    }
}

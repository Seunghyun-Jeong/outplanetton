package com.example.sns.config;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorViewResolver;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.view.RedirectView;

/**
 * 없는 페이지를 열면 홈으로 보내고, 홈의 스크립트(notify.js)가 notice를 보고 토스트를 띄운다.
 * 스프링 부트는 Accept에 text/html이 있는 요청의 오류에서만 부르므로 fetch, 스크립트, 사진은 그대로 404다.
 */
@Component
class NotFoundPageRedirect implements ErrorViewResolver {

    @Override
    public ModelAndView resolveErrorView(HttpServletRequest request, HttpStatus status, Map<String, Object> model) {
        if (status != HttpStatus.NOT_FOUND) {
            return null;
        }
        // 지금 request는 /error라서 원래 주소는 속성에서 읽는다
        String uri = (String) request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        // 홈이 404면 홈으로 보내는 것이 끝없이 반복된다
        if (AuthFailureResponder.isApiPath(uri) || uri.equals("/")) {
            return null;
        }
        RedirectView home = new RedirectView("/?notice=not-found");
        // 끄지 않으면 GlobalModelAttributeAdvice가 담은 로그인 사용자 정보가 주소에 붙는다
        home.setExposeModelAttributes(false);
        return new ModelAndView(home);
    }
}

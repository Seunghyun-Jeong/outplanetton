// 로그인과 회원가입 화면이 같이 쓰는 검사, 오류 표시, 전송
(function () {
  'use strict';

  // 규칙 값은 서버(UserSignUpRequest)가 입력란의 data 속성으로 넘긴다
  function usernameError(value, rule) {
    if (value.length < Number(rule.min) || value.length > Number(rule.max)) return rule.lengthMessage;
    return new RegExp(rule.regex).test(value) ? null : rule.patternMessage;
  }

  function passwordStates(value, regexes) {
    return regexes.map(regex => new RegExp(regex).test(value));
  }

  /** 서버 오류를 보일 곳. 화면에 있는 입력란의 field가 아니면 폼 전체 오류다 */
  function splitError(data, fields) {
    return { field: fields.includes(data.field) ? data.field : null, message: data.message || null };
  }

  function fieldErrorText(input) {
    return document.getElementById(input.getAttribute('aria-describedby')).querySelector('.field-error');
  }

  // message 없이 부르면 안내는 그대로 두고 입력란만 오류로 표시한다(비밀번호 조건 목록)
  function showFieldError(input, message) {
    input.setAttribute('aria-invalid', 'true');
    fieldErrorText(input).textContent = message || '';
  }

  function clearFieldError(input) {
    input.removeAttribute('aria-invalid');
    fieldErrorText(input).textContent = '';
  }

  function showFormError(form, message) {
    form.querySelector('.form-error').textContent = message;
  }

  function send(form, url, options, { fields, failMessage, networkMessage, onSuccess }) {
    // 응답이 오기 전에 다시 누르면 요청이 두 번 나간다. 실패했을 때만 다시 누를 수 있게 한다
    const button = form.querySelector('[type="submit"]');
    button.disabled = true;

    fetch(url, options)
      .then(async response => {
        const data = await response.json();
        if (response.ok) {
          onSuccess(data);
          return;
        }
        button.disabled = false;
        const error = splitError(data, fields);
        if (error.field) {
          const input = form.querySelector('#' + error.field);
          showFieldError(input, error.message || failMessage);
          input.focus();
        } else {
          showFormError(form, error.message || failMessage);
        }
      })
      .catch(error => {
        console.error('요청 실패:', url, error);
        showFormError(form, networkMessage);
        button.disabled = false;
      });
  }

  window.authForm = {
    usernameError, passwordStates, splitError,
    showFieldError, clearFieldError, showFormError, send
  };
})();

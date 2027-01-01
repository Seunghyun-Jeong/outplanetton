// 가입과 비밀번호 변경의 입력 판정. React 화면(frontend/)이 import하고, SignUpRuleViewTest가 서버 검증과 비교한다
(function () {
  'use strict';

  // 규칙 값은 서버(UserSignUpRequest)가 넘긴다
  function usernameError(value, rule) {
    if (value.length < Number(rule.min) || value.length > Number(rule.max)) return rule.lengthMessage;
    return new RegExp(rule.regex).test(value) ? null : rule.patternMessage;
  }

  function passwordStates(value, regexes) {
    return regexes.map(regex => new RegExp(regex).test(value));
  }

  function confirmError(password, confirm) {
    return password === confirm ? null : '비밀번호가 일치하지 않습니다.';
  }

  function conditionState(met) {
    return met ? '충족' : '미충족';
  }

  /** 서버 오류를 보일 곳. 화면에 있는 입력란의 field가 아니면 폼 전체 오류다 */
  function splitError(data, fields) {
    return { field: fields.includes(data.field) ? data.field : null, message: data.message || null };
  }

  window.authForm = { usernameError, passwordStates, confirmError, conditionState, splitError };
})();

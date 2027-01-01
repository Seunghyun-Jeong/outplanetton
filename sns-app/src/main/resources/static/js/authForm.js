// 입력 검사, 오류 표시, 전송. 비밀번호 변경 화면은 전부 쓰고, React의 로그인, 가입 화면(frontend/)은
// DOM을 만지지 않는 함수만 import한다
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

  /** 새 비밀번호와 확인란(fragments/passwordFields)의 조건 표시를 걸고, bindChecks에 넣을 검사를 돌려준다 */
  function passwordChecks(password, passwordConfirm) {
    const conditions = Array.from(document.getElementById(password.getAttribute('aria-describedby'))
      .querySelectorAll('.password-rules li'));

    function updateConditions() {
      const states = passwordStates(password.value, conditions.map(item => item.dataset.regex));
      conditions.forEach((item, i) => {
        item.classList.toggle('met', states[i]);
        item.querySelector('.sr-only').textContent = conditionState(states[i]);
      });
      return states.every(Boolean);
    }

    function checkPassword() {
      const valid = updateConditions();
      if (!valid) showFieldError(password);
      return valid;
    }

    function checkConfirm() {
      const error = confirmError(password.value, passwordConfirm.value);
      if (error) showFieldError(passwordConfirm, error);
      return !error;
    }

    password.addEventListener('input', () => {
      updateConditions();
      clearFieldError(passwordConfirm);
    });
    password.addEventListener('blur', () => {
      if (passwordConfirm.value) checkConfirm();
    });
    // 브라우저가 입력값을 되살려 놓았을 수 있다
    updateConditions();

    return [[password, checkPassword], [passwordConfirm, checkConfirm]];
  }

  /**
   * 입력란마다 검사를 건다. checks는 [입력란, 틀리면 오류를 보이고 false를 돌려주는 함수] 목록이다.
   * 돌려주는 함수는 전송 전에 모두 검사하고 처음 틀린 입력란으로 초점을 옮긴다
   */
  function bindChecks(form, checks) {
    // 벗어날 때는 오류를 보이기만 한다. 여기서 지우면 서버가 준 오류(아이디 중복)가 사라진다
    checks.forEach(([input, check]) => {
      input.addEventListener('blur', () => {
        if (input.value) check();
      });
      input.addEventListener('input', () => clearFieldError(input));
    });

    return () => {
      showFormError(form, '');
      checks.forEach(([input]) => clearFieldError(input));
      const invalid = checks.filter(([, check]) => !check());
      if (invalid.length) invalid[0][0].focus();
      return !invalid.length;
    };
  }

  // onRejected가 true를 돌려주면 그 화면이 직접 처리한 것이라 오류를 표시하지 않는다
  function send(form, url, options, { fields, failMessage, networkMessage, onSuccess, onRejected }) {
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
        if (onRejected && onRejected(data)) return;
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
    usernameError, passwordStates, confirmError, conditionState, splitError,
    showFieldError, clearFieldError, showFormError, send, passwordChecks, bindChecks
  };
})();

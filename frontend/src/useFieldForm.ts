import { FormEvent, useRef, useState } from 'react';
import { ApiError, errorMessage } from './api';

/**
 * 입력란 옆에 오류를 보이는 폼(가입, 비밀번호 변경)의 오류 상태와 검사.
 * fields는 화면 순서대로 적은 입력란의 id다. check는 틀리면 보일 문구를, 맞으면 null을 돌려준다.
 * 문구가 빈 문자열이면 안내(비밀번호 조건 목록)를 그대로 두고 입력란만 오류로 표시한다
 */
export function useFieldForm<F extends string>(
  fields: readonly F[],
  check: (field: F, value: (field: F) => string) => string | null,
) {
  const inputs = useRef({} as Record<F, HTMLInputElement | null>);
  const [errors, setErrors] = useState<Partial<Record<F, string>>>({});
  const [formError, setFormError] = useState('');

  const value = (field: F) => inputs.current[field]!.value;

  // 벗어날 때는 오류를 보이기만 한다. 여기서 지우면 서버가 준 오류(아이디 중복)가 사라진다
  function checkOnBlur(field: F) {
    const error = check(field, value);
    if (error !== null) setErrors((previous) => ({ ...previous, [field]: error }));
  }

  function clear(...targets: F[]) {
    setErrors((previous) => {
      const next = { ...previous };
      targets.forEach((field) => delete next[field]);
      return next;
    });
  }

  /** 입력란에 붙일 속성. 벗어날 때 검사하고 입력하면 오류를 지운다 */
  function input(field: F) {
    return {
      id: field,
      'aria-describedby': `${field}Msg`,
      'aria-invalid': errors[field] !== undefined ? true : undefined,
      ref: (element: HTMLInputElement | null) => { inputs.current[field] = element; },
      onInput: () => clear(field),
      onBlur: () => { if (value(field)) checkOnBlur(field); },
    };
  }

  /** 전송 전에 모두 검사하고, 틀린 곳이 있으면 처음 틀린 입력란에 초점을 두고 false */
  function validate() {
    setFormError('');
    const found: Partial<Record<F, string>> = {};
    for (const field of fields) {
      const error = check(field, value);
      if (error !== null) found[field] = error;
    }
    setErrors(found);
    const first = fields.find((field) => found[field] !== undefined);
    if (first) inputs.current[first]!.focus();
    return !first;
  }

  /** 서버가 거절한 전송의 오류를 보인다. serverFields에 든 field면 그 입력란에, 아니면 버튼 위에 */
  function showServerError(error: Error, serverFields: F[], failMessage: string, networkMessage: string) {
    const { field } = window.authForm.splitError(error instanceof ApiError ? error.data : {}, serverFields);
    const message = errorMessage(error, failMessage, networkMessage);
    if (field) {
      setErrors({ [field]: message } as Partial<Record<F, string>>);
      inputs.current[field]!.focus();
    } else {
      setFormError(message);
    }
  }

  /** 검사를 통과하면 send를 부른다. 규칙을 아직 못 받았으면(notReady) 검사할 수 없어 그 문구만 보인다 */
  function submit(notReady: string | null, send: (form: HTMLFormElement) => void) {
    return (event: FormEvent<HTMLFormElement>) => {
      event.preventDefault();
      if (notReady) setFormError(notReady);
      else if (validate()) send(event.currentTarget);
    };
  }

  return { errors, formError, value, input, checkOnBlur, clear, submit, showServerError };
}

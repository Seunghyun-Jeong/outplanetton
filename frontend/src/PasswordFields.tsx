import { useState } from 'react';
import type { useSignUpRules } from './api';
import type { useFieldForm } from './useFieldForm';

type Conditions = NonNullable<ReturnType<typeof useSignUpRules>['data']>['passwordConditions'];

/** 새 비밀번호의 조건을 모두 채우지 않았으면 ''. 조건 목록이 안내라 문구는 없다. 조건을 받기 전에는 판정하지 않는다 */
export function newPasswordError(password: string, conditions: Conditions | undefined) {
  if (!conditions) return null;
  return window.authForm.passwordStates(password, conditions.map((condition) => condition.regex)).every(Boolean)
    ? null : '';
}

interface Props<F extends string> {
  form: ReturnType<typeof useFieldForm<F>>;
  field: F;
  label: string;
  confirmField: F;
  confirmLabel: string;
  /** 못 받았으면 조건 목록 대신 rulesStatus를 보인다 */
  conditions: Conditions | undefined;
  rulesStatus: string;
}

/** 새 비밀번호와 확인란 */
export function PasswordFields<F extends string>(
  { form, field, label, confirmField, confirmLabel, conditions, rulesStatus }: Props<F>,
) {
  const [password, setPassword] = useState('');
  const states = window.authForm.passwordStates(password, (conditions ?? []).map((condition) => condition.regex));

  return (
    <>
      <label htmlFor={field}>{label}</label>
      {/* maxlength를 걸지 않는다. 붙여 넣은 비밀번호가 모르는 사이에 잘린다 */}
      <input type="password" name={field} autoComplete="new-password" {...form.input(field)}
        onInput={(event) => {
          setPassword(event.currentTarget.value);
          form.clear(field, confirmField);
        }}
        onBlur={() => {
          if (form.value(confirmField)) form.checkOnBlur(confirmField);
          if (form.value(field)) form.checkOnBlur(field);
        }} />
      <div className="field-msg" id={`${field}Msg`}>
        <p className="field-error" aria-live="polite">{form.errors[field]}</p>
        {conditions ? (
          <ul className="password-rules">
            {conditions.map((condition, i) => (
              <li key={condition.label} className={states[i] ? 'met' : undefined}>
                <span>{condition.label}</span>{' '}
                <span className="sr-only">{window.authForm.conditionState(states[i])}</span>
              </li>
            ))}
          </ul>
        ) : <p className="field-hint">{rulesStatus}</p>}
      </div>

      <label htmlFor={confirmField}>{confirmLabel}</label>
      <input type="password" autoComplete="new-password" {...form.input(confirmField)} />
      <div className="field-msg one-line" id={`${confirmField}Msg`}>
        <p className="field-error" aria-live="polite">{form.errors[confirmField]}</p>
      </div>
    </>
  );
}

// 입력 오류를 화면에 표시하는 함수 모음 (로그인/회원가입과 예약 화면이 함께 씀)

export function clearFieldErrors() {
    document.querySelectorAll('.field-error').forEach((slot) => (slot.textContent = ''));
    document.querySelectorAll('[aria-invalid]').forEach((input) => input.removeAttribute('aria-invalid'));
}

// 서버가 알려준 필드 이름에 해당하는 칸 아래에 사유를 보여줌
// onUnmatched: 화면에 해당 칸이 없는 오류를 어디에 보여줄지는 화면마다 달라서 함수로 받음
export function showFieldErrors(form, fieldErrors, onUnmatched) {
    fieldErrors.forEach((fieldError) => {
        const slot = form.querySelector(`[data-error-for="${fieldError.field}"]`);
        if (!slot) {
            onUnmatched(fieldError.message);
            return;
        }
        // 한 칸에 사유가 여러 개일 수 있어서 이어 붙임
        slot.textContent = `${slot.textContent} ${fieldError.message}`.trim();
        // endAfterStart처럼 같은 이름의 입력칸이 없는 오류도 있어서 ?. 로 확인
        form.elements.namedItem(fieldError.field)?.setAttribute('aria-invalid', 'true');
    });
}

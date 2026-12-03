import { request } from "./api.js";
import { loadEquipments } from "./equipments.js";
import { clearFieldErrors, showFieldErrors } from "./forms.js";
import { closeSlots, loadSlots, openSlots, showDate } from "./slots.js";

const equipmentPage = document.querySelector('#equipment-page');
const reservationPage = document.querySelector('#reservation-page');
const form = document.querySelector('#reservation-form');
const equipmentNumber = document.querySelector('#reservation-equipment');
const description = document.querySelector('#description');
const descriptionCount = document.querySelector('#description-count');
const cancelButton = document.querySelector('#reservation-cancel');
const listLink = document.querySelector('.sidebar-link');
const message = document.querySelector('#reservation-message');
const notice = document.querySelector('#equipment-notice');
const backButton = document.querySelector('#reservation-back');
const startTimeInput = document.querySelector('#start-time');
const startNowButton = document.querySelector('#start-now');
const endTimeInput = document.querySelector('#end-time');

// 설비의 상태 때문에 이 시간에는 예약할 수 없는 경우의 에러 코드 (설비 목록으로 돌아가 상태를 다시 확인해야 함)
// 시간 겹침(RESERVATION_TIME_CONFLICT)은 같은 화면에서 현황을 새로 보고 다른 시간을 고르면 되므로 포함하지 않음
// 락 대기 실패와 동시 수정 충돌은 같은 입력으로 다시 시도하면 되므로 포함하지 않음
const BACK_TO_LIST_CODES = ['EQUIPMENT_IN_USE', 'EQUIPMENT_UNDER_MAINTENANCE'];

// 지금 예약 화면에서 고른 설비
let selectedEquipment = null;

function showMessage(text) {
    message.textContent = text;
}

function updateCount() {
    descriptionCount.textContent = `${description.value.length} / ${description.maxLength}`;
}

function openReservation(equipment) {
    // 이전에 입력한 값과 오류가 남지 않게 비우고 시작
    form.reset();
    clearFieldErrors();
    updateCount();
    showMessage('');
    backButton.hidden = true;
    notice.hidden = true;
    selectedEquipment = equipment;
    openSlots(equipment.id);
    equipmentNumber.textContent = equipment.equipmentNumber;

    equipmentPage.hidden = true;
    reservationPage.hidden = false;
    description.focus();
}

export function closeReservation() {
    reservationPage.hidden = true;
    equipmentPage.hidden = false;
    notice.hidden = true;
    closeSlots();
}

// 카드의 예약 버튼이 보내는 신호를 받음
window.addEventListener('equipment:reserve', (event) => openReservation(event.detail));

description.addEventListener('input', updateCount);
cancelButton.addEventListener('click', closeReservation);
listLink.addEventListener('click', closeReservation);

form.addEventListener('submit', async (event) => {
    event.preventDefault();
    showMessage('');
    backButton.hidden = true;
    clearFieldErrors();

    const body = Object.fromEntries(new FormData(form));
    // 비어 있는 시간은 빈 글자가 아니라 null로 보내야 서버가 "시간을 입력해주세요"라고 알려줌
    body.startTime = body.startTime || null;
    body.endTime = body.endTime || null;

    const equipment = selectedEquipment;
    const submitButton = form.querySelector('button[type="submit"]');
    submitButton.disabled = true;

    try {
        await request(`/api/workorders/${equipment.id}/reserve`, { method: 'POST', body });
        closeReservation();
        notice.textContent = `${equipment.equipmentNumber} 예약이 완료됐습니다.`;
        notice.hidden = false;
        // 바뀐 상태(가동)를 보여주기 위해 목록을 다시 불러옴
        await loadEquipments();
    } catch (error) {
        // 로그인 만료는 api.js가 알리고 main.js가 로그인 화면으로 바꿈
        if (error.code === 'UNAUTHORIZED') {
            return;
        }
        if (error.fieldErrors) {
            showFieldErrors(form, error.fieldErrors, showMessage);
            return;
        }
        showMessage(error.message);
        // 시간이 겹쳤다면 그 사이 다른 사람이 예약했을 수 있으니 최신 현황을 다시 보여줌
        if (error.code === 'RESERVATION_TIME_CONFLICT') {
            loadSlots();
        }
        backButton.hidden = !BACK_TO_LIST_CODES.includes(error.code);
    } finally {
        submitButton.disabled = false;
    }
});

backButton.addEventListener('click', () => {
    closeReservation();
    loadEquipments();
});

startTimeInput.addEventListener('change', () => {
    // datetime-local의 값은 "2026-12-05T10:00" 형식이라 앞 10글자가 날짜
    if (startTimeInput.value) {
        showDate(startTimeInput.value.slice(0, 10));
    }
});

// datetime-local 입력칸이 받는 형식("2026-12-05T10:00")으로 브라우저의 현재 시각을 바꿈
function toInputValue(date) {
    const pad = (number) => String(number).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

startNowButton.addEventListener('click', () => {
    startTimeInput.value = toInputValue(new Date());
    // 값을 코드로 바꾸면 change 이벤트가 저절로 생기지 않아서 직접 알림 -> 예약 현황이 오늘로 맞춰짐
    startTimeInput.dispatchEvent(new Event('change'));
    endTimeInput.focus();
});
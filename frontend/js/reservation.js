import { clearFieldErrors } from "./forms.js";

const equipmentPage = document.querySelector('#equipment-page');
const reservationPage = document.querySelector('#reservation-page');
const form = document.querySelector('#reservation-form');
const equipmentNumber = document.querySelector('#reservation-equipment');
const description = document.querySelector('#description');
const descriptionCount = document.querySelector('#description-count');
const cancelButton = document.querySelector('#reservation-cancel');
const listLink = document.querySelector('.sidebar-link');

function updateCount() {
    descriptionCount.textContent = `${description.value.length} / ${description.maxLength}`;
}

function openReservation(equipment) {
    // 이전에 입력한 값과 오류가 남지 않게 비우고 시작
    form.reset();
    clearFieldErrors();
    updateCount();
    equipmentNumber.textContent = equipment.equipmentNumber;

    equipmentPage.hidden = true;
    reservationPage.hidden = false;
    description.focus();
}

export function closeReservation() {
    reservationPage.hidden = true;
    equipmentPage.hidden = false;
}

// 카드의 예약 버튼이 보내는 신호를 받음
window.addEventListener('equipment:reserve', (event) => openReservation(event.detail));

description.addEventListener('input', updateCount);
cancelButton.addEventListener('click', closeReservation);
listLink.addEventListener('click', closeReservation);

form.addEventListener('submit', (event) => {
    event.preventDefault(); // 서버로 보내는 부분은 다음 단계에서 작성
});
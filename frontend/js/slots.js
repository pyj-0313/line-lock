import { request } from './api.js';
import { setStateIcon, errorIconKind } from './state-icon.js';

const dateInput = document.querySelector('#slots-date');
const stateBox = document.querySelector('#slots-state');
const stateIcon = document.querySelector('#slots-state-icon');
const stateText = document.querySelector('#slots-state-text');
const retryButton = document.querySelector('#slots-retry');
const list = document.querySelector('#slots-list');

// 지금 보고 있는 설비
let currentEquipmentId = null;
// 요청마다 번호를 매겨서, 늦게 도착한 이전 요청의 응답을 무시하기 위한 값
let requestSeq = 0;

function showState(iconKind, text, canRetry = false) {
    setStateIcon(stateIcon, iconKind);
    stateText.textContent = text;
    stateBox.hidden = false;
    retryButton.hidden = !canRetry;
}

function hideState() {
    stateBox.hidden = true;
    retryButton.hidden = true;
}

// 고른 날짜와 같은 날이면 시간만, 다른 날이면 "12/01 22:00"처럼 날짜도 함께 보여줌 (자정에 걸친 예약 때문)
function formatTime(isoDateTime, selectedDate) {
    const date = isoDateTime.slice(0, 10);
    const time = isoDateTime.slice(11, 16);
    return date === selectedDate ? time : `${isoDateTime.slice(5, 10).replace('-', '/')} ${time}`;
}

// 서버 값은 textContent로만 넣음 (XSS 방지)
function createSlot(slot, selectedDate) {
    const item = document.createElement('li');
    item.className = 'slot';

    const time = document.createElement('strong');
    time.textContent = `${formatTime(slot.startTime, selectedDate)} ~ ${formatTime(slot.endTime, selectedDate)}`;

    const name = document.createElement('span');
    name.textContent = slot.requesterName ?? '알 수 없음';

    item.append(time, name);
    if (slot.mine) {
        const mine = document.createElement('span');
        mine.className = 'slot-mine';
        mine.textContent = '내 예약';
        item.append(mine);
    }
    return item;
}

export async function loadSlots() {
    const equipmentId = currentEquipmentId;
    const date = dateInput.value;
    const seq = ++requestSeq;

    list.replaceChildren();
    showState('loading', '정보를 불러오는 중입니다.');
    
    try {
        const slots = await request(`/api/equipments/${equipmentId}/reservations?date=${date}`);
        // 기다리는 사이 다른 날짜를 골랐다면 이 응답은 버림
        if (seq !== requestSeq) {
            return;
        }
        list.replaceChildren(...slots.map((slot) => createSlot(slot, date)));
        if (slots.length === 0) {
            showState('empty', '이 날은 예약이 없습니다.');
        } else {
            hideState();
        }
    } catch (error) {
        if (seq !== requestSeq || error.code === 'UNAUTHORIZED') {
            return;
        }
        showState(errorIconKind(error), error.message, true);
    }
}   

// 예약 화면을 열 때: 설비를 기억하고 오늘 날짜로 시작
export function openSlots(equipmentId) {
    currentEquipmentId = equipmentId;
    // 'sv-SE' 형식이 YYYY-MM-DD이고, toLocaleDateString은 브라우저의 지역 시간대 기준이라 한국 날짜가 나옴
    dateInput.value = new Date().toLocaleDateString('sv-SE');
    loadSlots();
}

// 시작 시간의 날짜를 바꾸면 현황도 그 날짜로 맞춤 (이미 같은 날짜이면 다시 불러오지 않음)
export function showDate(date) {
    if (dateInput.value === date) {
        return;
    }
    dateInput.value = date;
    loadSlots();
}

// 화면을 닫을 때: 아직 오지 않은 응답이 나중에 화면을 바꾸지 않게 무효화
export function closeSlots() {
    requestSeq++;
    list.replaceChildren();
    hideState();
}

dateInput.addEventListener('change', loadSlots);
retryButton.addEventListener('click', loadSlots);
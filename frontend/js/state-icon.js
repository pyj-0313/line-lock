// 목록 상태 안내(불러오는 중, 빈 목록, 오류)에 쓰는 아이콘: 종류 -> 이미지 파일
const ICON_FILES = {
    loading: 'images/icon-loading.svg',
    empty: 'images/icon-empty.svg',
    warning: 'images/icon-warning.svg',
    connectionError: 'images/icon-connection-error.svg',
};

// <img>에 종류에 맞는 아이콘을 넣음. data-kind는 CSS에서 불러오는 중 아이콘만 돌리는 데 씀
export function setStateIcon(image, kind) {
    image.src = ICON_FILES[kind];
    image.dataset.kind = kind;
}

// 서버에 닿지 못했으면 연결 오류 아이콘, 서버가 오류를 알려 줬으면 경고 아이콘
export function errorIconKind(error) {
    return error.code === 'NETWORK_ERROR' ? 'connectionError' : 'warning';
}

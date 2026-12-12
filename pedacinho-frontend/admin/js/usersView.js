import { createElement, formatDate, qs, show, hide } from './utils/domHelpers.js';
import { fetchUsers, approveUser, rejectUser } from './usersApi.js';

const STATUS_LABELS = { PENDING: 'Pendente', APPROVED: 'Aprovado', REJECTED: 'Rejeitado' };

let currentFilter = null; // null = "Todos"
let onAuthError = () => {};
let loadSeq = 0; // só a consulta mais recente desenha a lista
let sessionEpoch = 0; // muda quando a sessão termina: respostas da sessão anterior são descartadas

/**
 * Registra as abas de filtro. Chamar UMA vez por carga de página (app.js, no bootstrap).
 * authErrorHandler(status) é chamado em 401/403 — quem decide o que fazer (voltar ao login, mensagem) é app.js.
 */
export function initUsersView(authErrorHandler) {
    onAuthError = authErrorHandler;
    currentFilter = null;

    for (const tab of document.querySelectorAll('.filter-tab')) {
        tab.addEventListener('click', () => {
            currentFilter = tab.dataset.status || null;
            for (const t of document.querySelectorAll('.filter-tab')) {
                t.classList.toggle('filter-tab--active', t === tab);
            }
            loadUsers();
        });
    }
}

/** 401/403: encerra a sessão nesta tela. O que ainda estiver a caminho, da lista ou de uma ação, é ignorado. */
function endSession(status) {
    sessionEpoch += 1;
    loadSeq += 1;
    onAuthError(status);
}

/**
 * Consulta e desenha a lista. Se a consulta falhar, os usuários já exibidos ficam na tela.
 *
 * @param {{keepMessage?: boolean}} options keepMessage: o aviso atual (resultado de uma ação) não é apagado nem
 * substituído.
 * @returns {Promise<boolean|undefined>} true se a lista reflete o backend; false se a consulta falhou; undefined
 * se a resposta foi descartada (consulta mais nova em andamento ou sessão encerrada).
 */
export async function loadUsers({ keepMessage = false } = {}) {
    const seq = ++loadSeq;
    const listEl = qs('#users-list');
    const emptyEl = qs('#empty-message');
    const errorEl = qs('#panel-error');
    if (!keepMessage) hide(errorEl);

    let users;
    try {
        users = await fetchUsers(currentFilter);
    } catch (err) {
        if (seq !== loadSeq) return undefined;
        if (err.status === 401 || err.status === 403) {
            endSession(err.status);
            return undefined;
        }
        if (!keepMessage) {
            errorEl.textContent = listErrorMessage(err);
            show(errorEl);
        }
        return false;
    }
    if (seq !== loadSeq) return undefined;

    listEl.innerHTML = '';
    if (users.length === 0) {
        show(emptyEl);
    } else {
        hide(emptyEl);
        for (const user of users) {
            listEl.appendChild(renderUserCard(user));
        }
    }
    return true;
}

function renderUserCard(user) {
    const showActions = user.status === 'PENDING';

    return createElement('article', { className: 'user-card' }, [
        createElement('div', { className: 'user-card__info' }, [
            createElement('h3', { className: 'user-card__name' }, [user.name]),
            createElement('p', { className: 'user-card__email' }, [user.email]),
            createElement('p', { className: 'user-card__date' }, [`Cadastrado em ${formatDate(user.createdAt)}`]),
        ]),
        createElement('span', { className: `status-badge status-badge--${user.status.toLowerCase()}` }, [STATUS_LABELS[user.status]]),
        showActions
            ? createElement('div', { className: 'user-card__actions' }, [
                createElement('button', {
                    className: 'btn btn--approve',
                    type: 'button',
                    onClick: (event) => handleApprove(user.id, event.currentTarget),
                }, ['Aprovar']),
                createElement('button', {
                    className: 'btn btn--reject',
                    type: 'button',
                    onClick: (event) => handleReject(user.id, event.currentTarget),
                }, ['Rejeitar']),
            ])
            : createElement('span', {}, []),
    ]);
}

async function handleApprove(id, button) {
    await runAction(button, 'Aprovando...', () => approveUser(id), 'aprovado');
}

async function handleReject(id, button) {
    if (!window.confirm('Tem certeza que deseja rejeitar este cadastro? O usuário não poderá fazer login.')) {
        return;
    }
    await runAction(button, 'Rejeitando...', () => rejectUser(id), 'rejeitado');
}

/**
 * Desabilita o botão clicado (evita duplo clique), executa a ação UMA vez e recarrega a lista, sem exigir
 * refresh manual da página. Nunca repete a ação: sem resposta ou com erro 5xx, o backend pode tê-la aplicado,
 * então a tela avisa que o resultado não foi confirmado e mostra a situação que o backend devolver.
 */
async function runAction(button, loadingLabel, action, outcomeWord) {
    const epoch = sessionEpoch;
    const originalLabel = button.textContent;
    button.disabled = true;
    button.textContent = loadingLabel;

    const errorEl = qs('#panel-error');
    hide(errorEl);

    let failure = null;
    try {
        await action();
    } catch (err) {
        failure = err;
    }
    if (epoch !== sessionEpoch) return; // a sessão desta ação já terminou

    if (failure && (failure.status === 401 || failure.status === 403)) {
        endSession(failure.status);
        return;
    }

    const uncertain = failure !== null && isUncertain(failure);
    if (failure) {
        // 404 (usuário não encontrado) e 409 (já processado): o estado real mudou desde a última leitura da
        // lista; recarregar resolve a UI, e o motivo continua visível depois da recarga.
        errorEl.textContent = uncertain
            ? `Não foi possível confirmar se o cadastro foi ${outcomeWord}. A lista abaixo mostra a situação atual; confira antes de repetir.`
            : actionErrorMessage(failure);
        show(errorEl);
    }

    const refreshed = await loadUsers({ keepMessage: failure !== null });
    if (epoch !== sessionEpoch) return;
    if (uncertain && refreshed === false) {
        errorEl.textContent = `Não foi possível confirmar se o cadastro foi ${outcomeWord}. Recarregue a página e confira a situação antes de repetir.`;
    }

    // Se a lista foi redesenhada este botão já saiu da tela; se não foi, ele não pode ficar preso em "Aprovando...".
    button.disabled = false;
    button.textContent = originalLabel;
}

/** Sem resposta (rede, tempo esgotado) ou erro do servidor: a ação pode ter sido aplicada. */
function isUncertain(err) {
    return err.status === 0 || err.status === undefined || err.status >= 500;
}

function actionErrorMessage(err) {
    if (err.status === 404) return 'Este usuário não existe mais (talvez já tenha sido removido).';
    if (err.status === 409) return 'Este usuário já foi processado por outra ação — a lista foi atualizada.';
    return err.message || 'Ocorreu um erro inesperado.';
}

/** Falha da consulta (leitura): tentar de novo é seguro. Nunca repete o texto do navegador nem de um erro 5xx. */
function listErrorMessage(err) {
    if (err.timeout === true) return 'O servidor demorou para responder. Não foi possível carregar os usuários. Tente novamente em instantes.';
    if (err.status === 0 || err.status === undefined) return 'Não foi possível conectar ao servidor. Verifique sua conexão.';
    if (err.status >= 500) return 'Erro temporário do servidor. Tente novamente em instantes.';
    return err.message || 'Ocorreu um erro inesperado.';
}

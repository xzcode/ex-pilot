import { onMounted, onUnmounted, type Ref } from 'vue'

/** Presentation-only focus handling for native modal dialogs. */
export function useDialogFocus(dialog: Ref<HTMLDialogElement | undefined>, initialFocus?: () => HTMLElement | null | undefined) {
  let previous: HTMLElement | null = null
  onMounted(() => {
    previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    dialog.value?.showModal()
    initialFocus?.()?.focus({preventScroll:true})
  })
  onUnmounted(() => {
    if (dialog.value?.open) dialog.value.close()
    if (previous?.isConnected && !previous.closest('[inert]')) previous.focus({preventScroll:true})
  })

  function keepFocus(event: KeyboardEvent) {
    if (event.key !== 'Tab' || event.defaultPrevented || event.altKey || event.ctrlKey || event.metaKey || !dialog.value?.open) return
    const controls = Array.from(dialog.value.querySelectorAll<HTMLElement>('a[href],button,input,select,textarea,summary,[tabindex]'))
      .filter(element => element.tabIndex >= 0 && !element.matches(':disabled') && !element.closest('[inert]')
        && element.getClientRects().length > 0 && getComputedStyle(element).visibility !== 'hidden')
    const first = controls[0], last = controls.at(-1)
    if (!first || !last) { event.preventDefault(); dialog.value.focus(); return }
    const current = document.activeElement
    if (event.shiftKey && (current === first || !dialog.value.contains(current))) {
      event.preventDefault(); last.focus()
    } else if (!event.shiftKey && (current === last || !dialog.value.contains(current))) {
      event.preventDefault(); first.focus()
    }
  }

  return {keepFocus}
}

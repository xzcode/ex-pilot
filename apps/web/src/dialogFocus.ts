import { onBeforeUnmount, onMounted, type Ref } from 'vue'

/** Presentation-only focus handling for native modal dialogs. */
export function useDialogFocus(dialog: Ref<HTMLDialogElement | undefined>, initialFocus?: () => HTMLElement | null | undefined) {
  let previous: HTMLElement | null = null
  onMounted(() => {
    previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    dialog.value?.showModal()
    initialFocus?.()?.focus({preventScroll:true})
  })
  onBeforeUnmount(() => {
    const element=dialog.value, current=document.activeElement
    // The native close event is queued. A user can already have focused the
    // composer before that event removes the dialog; keep that newer choice.
    const restore=!current || current===document.body || !!element?.contains(current)
    if (element?.open) element.close()
    if (restore && previous?.isConnected && !previous.closest('[inert]')) previous.focus({preventScroll:true})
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

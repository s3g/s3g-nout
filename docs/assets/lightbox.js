const dialog = document.querySelector('.media-lightbox');
const preview = dialog.querySelector('img');

for (const link of document.querySelectorAll('[data-lightbox]')) {
  link.addEventListener('click', event => {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
    event.preventDefault();
    preview.alt = link.querySelector('img').alt;
    preview.src = link.href;
    dialog.showModal();
  });
}

dialog.addEventListener('click', event => {
  if (event.target === dialog) dialog.close();
});

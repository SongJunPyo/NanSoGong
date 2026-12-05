import CheckoutView from './CheckoutView';

export const metadata = { title: '주문서' };

export default async function CheckoutPage({ params }) {
  const { checkoutId } = await params;
  return <CheckoutView checkoutId={checkoutId} />;
}
